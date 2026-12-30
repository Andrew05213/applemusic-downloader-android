#pragma once

#include "auth_interaction.h"
#include <atomic>
#include <string>

namespace amdl {
enum class Action { Login = 1, Restore = 2, Logout = 3 };
enum class Result { Unavailable = 0, Authorized = 1, SignedOut = 2, Denied = 3,
                    Failed = 4, Cancelled = 5, Timeout = 6, Unsupported = 7 };
enum class Membership { Unknown = 0, Active = 1, Inactive = 2 };
struct Session {
    Membership membership = Membership::Unknown;
    std::string developer, user;
    Session() = default;
    Session(const Session&) = delete;
    ~Session() { auth_interaction_wipe(developer); auth_interaction_wipe(user); }
};

// A statically linked account-only implementation owns SDK startup and session
// storage. Use the SAME auth_interaction.cpp as this target; never start a
// second process, network listener or CLI. Restore must not prompt. Login calls
// login(ctx, owner); check cancelled before publishing or persisting a session.
Result account(Action action, const std::string& privateDir, uint64_t owner,
               const std::atomic_bool& cancelled, Session& session);
}
