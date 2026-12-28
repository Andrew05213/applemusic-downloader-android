#include <jni.h>
#include <arpa/inet.h>
#include <netinet/in.h>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <memory>
#include <mutex>
#include <string>
#include <stdexcept>
#include <thread>
#include <utility>
#include <vector>
#include <sys/socket.h>
#include <sys/stat.h>
#include <unistd.h>

#include "internal.h"
#include "logger.h"
#include "network_config.h"

extern "C" bool g_amdl_sdk_initialized = false;
extern "C" int amdl_lite_main(int argc, char** argv);
extern "C" void amdl_lite_set_capability(const char* value);
extern "C" void amdl_lite_stop_service();

#ifdef AMDL_HAVE_BRIDGE
extern "C" char* amdl_wrapper_download(const char* baseUrl, const char* capability,
                                        const char* adamId, const char* outPath);
extern "C" void amdl_wrapper_cancel();
extern "C" void amdl_wrapper_free(char* value);
#endif

namespace {
using Clock = std::chrono::steady_clock;

struct Bytes {
    std::string data;
    ~Bytes() { auth_interaction_wipe(data); }
    void u32(uint32_t x) {
        for (int shift = 24; shift >= 0; shift -= 8) data.push_back(char(x >> shift));
    }
    void text(const std::string& s) {
        if (s.size() > 16384) throw std::length_error("field");
        u32(uint32_t(s.size()));
        data.append(s);
    }
    jbyteArray send(JNIEnv* env) const {
        auto out = env->NewByteArray(jsize(data.size()));
        if (out) env->SetByteArrayRegion(out, 0, jsize(data.size()), reinterpret_cast<const jbyte*>(data.data()));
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
std::mutex serviceGate;
std::thread serviceThread;
std::atomic<bool> serviceFinished{true};
bool serviceDetached = false;

jbyteArray finish(JNIEnv* env, int result) {
    Bytes frame;
    frame.u32(uint32_t(result));
    if (result == 1) {
        frame.u32(0); // membership unknown
        frame.text(g_tokens.dev_token);
        frame.text(g_tokens.music_token);
    }
    return frame.send(env);
}

std::string readJavaString(JNIEnv* env, jstring value, bool* ok) {
    *ok = false;
    if (!value) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(value, chars);
    *ok = true;
    return out;
}

int mapOutcome(AuthOutcome outcome) {
    switch (outcome) {
        case AuthOutcome::Success: return 1;
        case AuthOutcome::AuthenticationFailed:
        case AuthOutcome::InvalidCredentials:
        case AuthOutcome::InvalidVerificationCode:
        case AuthOutcome::VerificationRequired: return 3;
        case AuthOutcome::Cancelled: return 5;
        case AuthOutcome::InteractionTimedOut: return 6;
        case AuthOutcome::UnsupportedDialog: return 7;
        case AuthOutcome::InteractionUnavailable: return 0;
        default: return 4;
    }
}

bool initializeEngine(const std::string& baseDir, const std::string& caBundle, const std::string& dns) {
    if (g_amdl_sdk_initialized) return true;
    if (baseDir.empty() || baseDir.size() > 240 || caBundle.empty() || caBundle.size() > 4000) return false;
    if (!std::ifstream(caBundle).good()) return false;
    setenv("ANDROID_DATA", "/data", 1);
    setenv("ANDROID_ROOT", "/system", 1);
    setenv("TZ", "UTC", 1);
    network_config::set_tls("auto");
    if (!set_dns_servers(dns.c_str()) || !set_ca_bundle(caBundle.c_str())) return false;
    Logger::get().configure(LogLevel::Error, "", 0);
    set_base_dir(baseDir.c_str());
    g_tokens.base_dir = baseDir;
    install_hooks();
    const std::string androidIdPath = baseDir + "/ANDROID_ID";
    auto validAndroidId = [](const std::string& value) {
        if (value.size() != 16) return false;
        for (char c : value) if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
        return true;
    };
    std::string androidId;
    {
        std::ifstream existing(androidIdPath, std::ios::binary);
        if (existing) {
            std::getline(existing, androidId);
            if (!androidId.empty() && androidId.back() == '\r') androidId.pop_back();
        }
    }
    if (!validAndroidId(androidId)) {
        unsigned char randomBytes[8]{};
        std::ifstream source("/dev/urandom", std::ios::binary);
        if (source) source.read(reinterpret_cast<char*>(randomBytes), sizeof(randomBytes));
        if (!source || source.gcount() != static_cast<std::streamsize>(sizeof(randomBytes))) {
            uint64_t fallback = static_cast<uint64_t>(reinterpret_cast<uintptr_t>(&randomBytes)) ^
                                static_cast<uint64_t>(Clock::now().time_since_epoch().count());
            for (int i = 0; i < 8; ++i) randomBytes[i] = static_cast<unsigned char>(fallback >> (i * 8));
        }
        char encoded[17];
        for (int i = 0; i < 8; ++i) std::snprintf(encoded + i * 2, 3, "%02x", randomBytes[i]);
        androidId.assign(encoded, 16);
        const std::string temporary = androidIdPath + ".tmp";
        {
            std::ofstream out(temporary, std::ios::binary | std::ios::trunc);
            if (out) out << androidId << '\n';
        }
        chmod(temporary.c_str(), 0600);
        if (std::rename(temporary.c_str(), androidIdPath.c_str()) != 0) std::remove(temporary.c_str());
        chmod(androidIdPath.c_str(), 0600);
    }
    const std::string deviceInfo = "Music/5.0.2/Android/10/Pixel 8/7663314/en-US/en-US/" + androidId;
    set_device_info(deviceInfo.c_str());
    g_reqCtx = init_ctx();
    if (!g_reqCtx.obj) return false;
    g_amdl_sdk_initialized = true;
    return true;
}

bool portOpen(int port) {
    int fd = socket(AF_INET, SOCK_STREAM, 0);
    if (fd < 0) return false;
    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_port = htons(uint16_t(port));
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    const bool ok = connect(fd, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) == 0;
    close(fd);
    return ok;
}

bool validCapability(const std::string& value) {
    if (value.size() < 32 || value.size() > 128) return false;
    for (char c : value) if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
    return true;
}
} // namespace

#define API(fn) Java_dev_amdl_wrapper_lite_WrapperLiteNative_##fn

extern "C" JNIEXPORT jbyteArray JNICALL API(nativeLogin)(JNIEnv* env, jobject, jlong owner,
        jstring baseDirValue, jstring caBundleValue, jstring dnsValue) {
    if (owner <= 0) return finish(env, 4);
    bool ok1 = false, ok2 = false, ok3 = false;
    std::string baseDir = readJavaString(env, baseDirValue, &ok1);
    std::string caBundle = readJavaString(env, caBundleValue, &ok2);
    std::string dns = readJavaString(env, dnsValue, &ok3);
    if (!ok1 || !ok2 || !ok3) return finish(env, 4);

    auto op = std::make_shared<Operation>(uint64_t(owner));
    {
        std::lock_guard<std::mutex> lock(gate);
        if (active) return finish(env, 0);
        active = op;
    }
    int result = 4;
    try {
        if (!initializeEngine(baseDir, caBundle, dns)) {
            result = 4;
        } else {
            const auto accept = [op](AuthInteractionRequest q) {
                auto deadline = Clock::now() + std::chrono::milliseconds(q.expires_after_ms);
                std::lock_guard<std::mutex> lock(gate);
                if (active != op || op->cancelled || q.downstream_attempt_id != op->owner ||
                    q.protocol_version != 1 || op->pending) {
                    cancel_auth_interaction(q.attempt_id);
                    return;
                }
                op->expires = deadline;
                op->pending.reset(new AuthInteractionRequest(std::move(q)));
            };
            if (set_auth_interaction_handler(accept) && !op->cancelled) {
                const bool loggedIn = login(g_reqCtx, op->owner);
                if (op->cancelled) result = 5;
                else if (!loggedIn) result = mapOutcome(last_auth_outcome());
                else if (!cache_login_tokens()) result = 4;
                else {
                    g_tokens.base_dir = baseDir;
                    result = g_tokens.save() ? 1 : 4;
                }
            } else {
                result = 0;
            }
        }
    } catch (...) {
        result = 4;
    }
    set_auth_interaction_handler({});
    {
        std::lock_guard<std::mutex> lock(gate);
        active.reset();
        op->pending.reset();
        if (op->cancelled) result = 5;
    }
    if (env->ExceptionCheck()) return nullptr;
    try { return finish(env, result); }
    catch (...) { return finish(env, 4); }
}

extern "C" JNIEXPORT jbyteArray JNICALL API(poll)(JNIEnv* env, jobject, jlong owner) {
    std::lock_guard<std::mutex> lock(gate);
    if (!active || active->owner != uint64_t(owner) || !active->pending) return nullptr;
    auto q = std::move(active->pending);
    auto left = std::chrono::duration_cast<std::chrono::milliseconds>(active->expires - Clock::now()).count();
    if (left <= 0) return nullptr;
    try {
        Bytes b;
        b.u32(q->protocol_version); b.u32(uint32_t(q->attempt_id >> 32)); b.u32(uint32_t(q->attempt_id));
        b.u32(uint32_t(q->request_id >> 32)); b.u32(uint32_t(q->request_id));
        b.u32(uint32_t(q->kind)); b.u32(uint32_t(left));
        b.text(q->title); b.text(q->message);
        b.u32(uint32_t(q->buttons.size()));
        for (const auto& button : q->buttons) {
            b.u32(uint32_t(button.id >> 32)); b.u32(uint32_t(button.id));
            b.text(button.label); b.u32(uint32_t(button.role)); b.u32(button.enabled ? 1 : 0);
        }
        b.u32(uint32_t(q->fields.size()));
        for (const auto& f : q->fields) {
            b.u32(uint32_t(f.id >> 32)); b.u32(uint32_t(f.id));
            b.u32(uint32_t(f.type)); b.text(f.label); b.u32(f.required ? 1 : 0);
            b.u32(f.min_bytes); b.u32(f.max_bytes); b.u32(f.digits_only ? 1 : 0);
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
        answer.attempt_id = uint64_t(attempt); answer.request_id = uint64_t(request);
        answer.button_id = uint64_t(button);
        answer.values.resize(size_t(n));
        for (int i = 0; i < n; ++i) {
            jlong id = 0;
            env->GetLongArrayRegion(ids, i, 1, &id);
            auto bytes = static_cast<jbyteArray>(env->GetObjectArrayElement(input, i));
            if (!bytes || env->ExceptionCheck()) return 3;
            const auto size = env->GetArrayLength(bytes);
            if (size > 4096) return 3;
            auto& value = answer.values[size_t(i)];
            value.field_id = uint64_t(id);
            value.value.resize(size_t(size));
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

extern "C" JNIEXPORT jint JNICALL API(start)(JNIEnv* env, jobject, jstring baseDirValue,
        jstring caBundleValue, jstring dnsValue, jint port, jstring capabilityValue) {
    bool ok1 = false, ok2 = false, ok3 = false, ok4 = false;
    std::string baseDir = readJavaString(env, baseDirValue, &ok1);
    std::string caBundle = readJavaString(env, caBundleValue, &ok2);
    std::string dns = readJavaString(env, dnsValue, &ok3);
    std::string capability = readJavaString(env, capabilityValue, &ok4);
    if (!ok1 || !ok2 || !ok3 || !ok4 || port < 1024 || port > 65535 || !validCapability(capability))
        return 1;
    std::lock_guard<std::mutex> lock(serviceGate);
    if (serviceThread.joinable()) {
        if (!serviceFinished.load()) return serviceDetached ? 4 : 2;
        serviceThread.join();
    }
    if (serviceDetached) return 4;
    amdl_lite_set_capability(capability.c_str());
    std::vector<std::string> args = {
        "wrapper-lite", "--native-service", "--host", "127.0.0.1", "--port", std::to_string(port),
        "--base-dir", baseDir, "--ca-bundle", caBundle, "--dns", dns, "--log-level", "error"
    };
    serviceFinished.store(false);
    serviceThread = std::thread([args = std::move(args)]() mutable {
        std::vector<char*> argv;
        argv.reserve(args.size() + 1);
        for (auto& value : args) argv.push_back(value.data());
        argv.push_back(nullptr);
        amdl_lite_main(int(argv.size()) - 1, argv.data());
        serviceFinished.store(true);
    });
    for (int i = 0; i < 200; ++i) {
        if (portOpen(port)) return 0;
        if (serviceFinished.load()) {
            serviceThread.join();
            return 3;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(50));
    }
    amdl_lite_stop_service();
    for (int i = 0; i < 40 && !serviceFinished.load(); ++i)
        std::this_thread::sleep_for(std::chrono::milliseconds(50));
    if (serviceFinished.load()) serviceThread.join();
    else { serviceThread.detach(); serviceDetached = true; }
    return 3;
}

extern "C" JNIEXPORT jint JNICALL API(stop)(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(serviceGate);
    if (!serviceThread.joinable()) return 0;
    amdl_lite_stop_service();
    serviceThread.join();
    serviceFinished.store(true);
    return 0;
}

extern "C" JNIEXPORT jstring JNICALL API(download)(JNIEnv* env, jobject, jstring baseUrlValue,
        jstring capabilityValue, jstring adamIdValue, jstring outPathValue) {
#ifdef AMDL_HAVE_BRIDGE
    bool ok1 = false, ok2 = false, ok3 = false, ok4 = false;
    std::string baseUrl = readJavaString(env, baseUrlValue, &ok1);
    std::string capability = readJavaString(env, capabilityValue, &ok2);
    std::string adamId = readJavaString(env, adamIdValue, &ok3);
    std::string outPath = readJavaString(env, outPathValue, &ok4);
    if (!ok1 || !ok2 || !ok3 || !ok4) return env->NewStringUTF("invalid_argument");
    char* error = amdl_wrapper_download(baseUrl.c_str(), capability.c_str(), adamId.c_str(), outPath.c_str());
    if (!error) return nullptr;
    jstring message = env->NewStringUTF(error);
    amdl_wrapper_free(error);
    return message;
#else
    (void)baseUrlValue; (void)capabilityValue; (void)adamIdValue; (void)outPathValue;
    return env->NewStringUTF("bridge_unavailable");
#endif
}

extern "C" JNIEXPORT void JNICALL API(cancelDownload)(JNIEnv*, jobject) {
#ifdef AMDL_HAVE_BRIDGE
    amdl_wrapper_cancel();
#endif
}
