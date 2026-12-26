#include "provider.h"
#include <jni.h>
#include <chrono>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <vector>

namespace {
using namespace amdl;
using Clock = std::chrono::steady_clock;

// Private binary frames preserve uint64 identifiers and standard UTF-8. There
// is no serialization to logcat, Intents, saved state or the filesystem.
struct Bytes {
    std::string data;
    ~Bytes() { auth_interaction_wipe(data); }
    void u32(uint32_t x) {
        for (int shift = 24; shift >= 0; shift -= 8) data.push_back(char(x >> shift));
    }
    void id(uint64_t x) { u32(x >> 32); u32(uint32_t(x)); }
    void text(const std::string& s) {
        if (s.size() > 16384) throw std::length_error("field");
        u32(s.size()); data.append(s);
    }
    jbyteArray send(JNIEnv* env) const {
        auto out = env->NewByteArray(data.size());
        if (out) env->SetByteArrayRegion(out, 0, data.size(), reinterpret_cast<const jbyte*>(data.data()));
        return out;
    }
};
struct Operation {
    std::atomic_bool cancelled{false};
    uint64_t owner;
    Clock::time_point expires;
    std::unique_ptr<AuthInteractionRequest> pending;
    explicit Operation(uint64_t id) : owner(id) {}
};
std::mutex gate;
std::shared_ptr<Operation> active;
jbyteArray finish(JNIEnv* env, Result result, const Session* session = nullptr) {
    Bytes frame;
    frame.u32(static_cast<uint32_t>(result));
    if (result == Result::Authorized && session) {
        frame.u32(static_cast<uint32_t>(session->membership));
        frame.text(session->developer);
        frame.text(session->user);
    }
    return frame.send(env);
}
}

#define API(fn) Java_dev_amdl_mobile_WrapperNative_##fn

extern "C" JNIEXPORT jboolean JNICALL API(available)(JNIEnv*, jobject) {
#ifdef AMDL_ACCOUNT_PROVIDER
    return true;
#else
    return false;
#endif
}

extern "C" JNIEXPORT jbyteArray JNICALL API(execute)(JNIEnv* env, jobject, jlong owner, jint action, jstring path) {
#ifndef AMDL_ACCOUNT_PROVIDER
    return finish(env, Result::Unavailable);
#else
    if (owner <= 0 || action < 1 || action > 3 || !path) return finish(env, Result::Failed);
    auto op = std::make_shared<Operation>(uint64_t(owner));
    {
        std::lock_guard<std::mutex> lock(gate);
        if (active) return finish(env, Result::Unavailable);
        active = op;
    }
    Session session;
    Result result = Result::Failed;
    try {
        const char* chars = env->GetStringUTFChars(path, nullptr);
        if (!chars) throw std::runtime_error("path");
        std::string dir(chars);
        env->ReleaseStringUTFChars(path, chars);
        const auto accept = [op, action](AuthInteractionRequest q) {
            auto deadline = Clock::now() + std::chrono::milliseconds(q.expires_after_ms);
            std::lock_guard<std::mutex> lock(gate);
            if (active != op || op->cancelled || action != int(Action::Login) ||
                q.downstream_attempt_id != op->owner || q.protocol_version != 1 || op->pending) {
                cancel_auth_interaction(q.attempt_id);
                return;
            }
            op->expires = deadline;
            op->pending.reset(new AuthInteractionRequest(std::move(q)));
        };
        if (set_auth_interaction_handler(accept) && !op->cancelled)
            result = account(Action(action), dir, op->owner, op->cancelled, session);
    } catch (...) { result = Result::Failed; }
    set_auth_interaction_handler({});
    {
        std::lock_guard<std::mutex> lock(gate);
        active.reset();
        op->pending.reset();
        if (op->cancelled) result = Result::Cancelled;
    }
    if (env->ExceptionCheck()) return nullptr;
    try { return finish(env, result, &session); }
    catch (...) { return finish(env, Result::Failed); }
#endif
}

extern "C" JNIEXPORT jbyteArray JNICALL API(poll)(JNIEnv* env, jobject, jlong owner) {
    std::lock_guard<std::mutex> lock(gate);
    if (!active || active->owner != uint64_t(owner) || !active->pending) return nullptr;
    auto q = std::move(active->pending);
    auto left = std::chrono::duration_cast<std::chrono::milliseconds>(active->expires - Clock::now()).count();
    if (left <= 0) return nullptr;
    try {
        Bytes b;
        b.u32(q->protocol_version); b.id(q->attempt_id); b.id(q->request_id);
        b.u32(uint32_t(q->kind)); b.u32(left);
        b.text(q->title); b.text(q->message);
        b.u32(q->buttons.size());
        for (const auto& button : q->buttons) {
            b.id(button.id); b.text(button.label); b.u32(uint32_t(button.role)); b.u32(button.enabled);
        }
        b.u32(q->fields.size());
        for (const auto& f : q->fields) {
            b.id(f.id); b.u32(uint32_t(f.type)); b.text(f.label); b.u32(f.required);
            b.u32(f.min_bytes); b.u32(f.max_bytes); b.u32(f.digits_only);
        }
        return b.send(env);
    } catch (...) {
        cancel_auth_interaction(q->attempt_id);
        return nullptr;
    }
}

extern "C" JNIEXPORT jint JNICALL API(answer)(JNIEnv* env, jobject, jlong owner, jlong attempt,
        jlong request, jlong button, jlongArray ids, jobjectArray input) {
    std::lock_guard<std::mutex> lock(gate);
    if (!active || active->owner != uint64_t(owner) || active->cancelled) return 1;
    if (!ids || !input) return 3;
    const auto n = env->GetArrayLength(ids);
    if (n > 16 || env->GetArrayLength(input) != n) return 3;
    try {
        AuthInteractionResponse answer;
        answer.disposition = AuthInteractionDisposition::Submit;
        answer.attempt_id = attempt; answer.request_id = request; answer.button_id = button;
        answer.values.resize(n);
        for (int i = 0; i < n; ++i) {
            jlong id = 0;
            env->GetLongArrayRegion(ids, i, 1, &id);
            auto bytes = static_cast<jbyteArray>(env->GetObjectArrayElement(input, i));
            if (!bytes || env->ExceptionCheck()) return 3;
            auto size = env->GetArrayLength(bytes);
            if (size > 4096) return 3;
            auto& value = answer.values[i];
            value.field_id = id;
            value.value.resize(size);
            if (size) env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<jbyte*>(&value.value[0]));
            env->DeleteLocalRef(bytes);
            if (env->ExceptionCheck()) return 3;
        }
        return jint(submit_auth_interaction_response(std::move(answer)));
    } catch (...) { return 3; }
}

extern "C" JNIEXPORT void JNICALL API(cancel)(JNIEnv*, jobject, jlong owner) {
    std::lock_guard<std::mutex> lock(gate);
    if (active && active->owner == uint64_t(owner)) {
        active->cancelled = true;
        active->pending.reset();
        cancel_auth_interaction(current_auth_interaction_attempt());
    }
}
