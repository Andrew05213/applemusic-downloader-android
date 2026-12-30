// Offline instrumentation APK only. Exercise Wrapper's real interaction engine
// with two synthetic challenges; never contact Apple or persist a session.
#include "../../main/cpp/provider.h"
#include "auth_interaction_internal.h"
#include <utility>

namespace amdl {
namespace {
using Step = AuthInteractionResult;
using Field = AuthInteractionFieldType;
std::atomic_bool signedIn{false};

struct Attempt {
    uint64_t id;
    ~Attempt() { if (id) auth_interaction_end_attempt(id); }
};

Result failure(Step step) {
    switch (step) {
        case Step::Cancelled: return Result::Cancelled;
        case Step::TimedOut: return Result::Timeout;
        case Step::Unsupported: return Result::Unsupported;
        case Step::Unavailable:
        case Step::NotHandled: return Result::Unavailable;
        default: return Result::Failed;
    }
}

bool matches(const AuthInteractionResponse& response, uint64_t id, const char* expected) {
    for (const auto& field : response.values)
        if (field.field_id == id) return field.value == expected;
    return false;
}

Result login(uint64_t owner, const std::atomic_bool& cancelled) {
    Attempt attempt{auth_interaction_begin_attempt(owner)};
    if (!attempt.id) return Result::Unavailable;
    if (cancelled) return Result::Cancelled;
    {
        AuthInteractionRequest q;
        q.kind = AuthInteractionKind::Credentials;
        q.title = "Offline test login";
        const auto account = auth_interaction_item_id();
        const auto password = auth_interaction_item_id();
        q.fields = {{account, Field::Account, "Account", true, 1, AuthInteractionLimits::Account},
                    {password, Field::Secret, "Password"}};
        q.buttons = {{auth_interaction_item_id(), "Continue", AuthInteractionButtonRole::Submit}};
        AuthInteractionResponse response;
        const auto step = auth_interaction_ask(std::move(q), response);
        if (step != Step::Answered) return failure(step);
        if (!matches(response, account, "fixture@example.invalid") ||
            !matches(response, password, "offline-test")) return Result::Denied;
    }
    if (cancelled) return Result::Cancelled;
    AuthInteractionRequest q;
    q.kind = AuthInteractionKind::VerificationCode;
    q.title = "Offline test verification";
    const auto code = auth_interaction_item_id();
    q.fields = {{code, Field::VerificationCode, "Verification code", true, 6, 6, true}};
    q.buttons = {{auth_interaction_item_id(), "Verify", AuthInteractionButtonRole::Submit}};
    AuthInteractionResponse response;
    const auto step = auth_interaction_ask(std::move(q), response);
    if (step != Step::Answered) return failure(step);
    if (!matches(response, code, "123456")) return Result::Denied;

    // A completed attempt has no terminal error; a late cancellation takes precedence.
    const auto status = auth_interaction_end_attempt(std::exchange(attempt.id, 0));
    return status == Step::NotHandled ? Result::Authorized : failure(status);
}
} // namespace

Result account(Action action, const std::string&, uint64_t owner,
               const std::atomic_bool& cancelled, Session& session) {
    if (action == Action::Logout) {
        signedIn = false;
        return Result::SignedOut;
    }
    if (cancelled) return Result::Cancelled;
    if (action == Action::Login) {
        const auto result = login(owner, cancelled);
        if (result != Result::Authorized) return result;
    } else if (action != Action::Restore || !signedIn) {
        return Result::SignedOut;
    }
    session.membership = Membership::Unknown;
    session.developer = "fixture-dev";
    session.user = "fixture-user";
    if (cancelled) return Result::Cancelled;
    signedIn = true;
    return Result::Authorized;
}
} // namespace amdl
