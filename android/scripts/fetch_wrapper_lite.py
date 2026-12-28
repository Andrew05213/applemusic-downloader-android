"""Fetch and pin the Wrapper Lite sources used by the Android engine process."""
import hashlib
from pathlib import Path
from tempfile import NamedTemporaryFile
from urllib.request import urlopen

WORK_REV = "14a3f7b9845e78e3ff46f73f05c2630be0333f60"
ARM64_REV = "a557c75126289fa43360167b889e58bb79c3eb8d"
ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "mobile" / "build" / "wrapper-lite" / "src"

WORK_FILES = {
    "LICENSE": "fa8f96a9f842f192167c6c2f4bbeccfbb165f5b4b87b47d1b70f1ce50793012a",
    "lite/apple_api.cpp": "989c542669f028a89de6f7190a3256826d7ceaa0177123cc34de9a7d69fbb3a3",
    "lite/auth_diagnostics.h": "e82a9dea9287af9c7b0eb89f43c53e5d15e55f959ddf65aa62a252ac603ce133",
    "lite/auth_events.h": "a1818999f486b3d623741b81dbcf22924cf7d31e29911d49d04f20da480e7171",
    "lite/auth_input.h": "ecea50050e59c9d3f8f87ed251ce0ba8ae294c3d6d39282d1fcac16b35a5f0c7",
    "lite/auth_interaction_internal.h": "174d42ac43b6bb08fc789d5fa59e54878a66256c54a7c4e1e92bdcfeb06b7b00",
    "lite/auth_interaction.cpp": "67f7e401db69708d0774f617f62058acb45a5d12a6eded7b1cdeaf46cae7e069",
    "lite/auth_interaction.h": "22557d7caa853b6e0b8e9d8fad075f830a0ef97ab936fa4ba28629ab8659eeda",
    "lite/auth_policy.h": "87bb6e867029916368b83ca762a1fb8940246e3d5aeb3f544447d0c46b1663e9",
    "lite/auth_sdk_interaction.cpp": "ab5cdb55b911bb40bbb94878ff6130149a4294922fc9def4ed67daf22dfc29fa",
    "lite/auth.cpp": "cd7ab75d4db50e8db932e37b249c1101d9a483a1209521e1f15e62da7bf37bbe",
    "lite/bridge.cpp": "6688e7840586234b29f7baae4e1e18dbd12c1b01222ae6f93584597b6af8a6b3",
    "lite/httplib.h": "6cebcd9e8b7ef2764de514d3a311e4ead9ed769f95205d909ea63b0fa38af76e",
    "lite/internal.h": "67ca55212c50ca48b3b8b56547685d95f898ef714e9f7c703887b0abb459a056",
    "lite/library_ownership.h": "65a79c40172a37e001873fb177ddcb00bbb9cedd831758f18ac71b10375fca3b",
    "lite/lite_main.cpp": "cbe43f4c92cc92c1f0f3a5c26ec21881d3092e3aac5a47c1d5a2acb07be6a606",
    "lite/lite.h": "327a1de4f5b0f7b207c26fb461a42749a9f12ea5c176bc083794e5c83e769e82",
    "lite/logger.h": "621c590233b5c66985787d37475e8521288bbd610db815c79c99d1abf8a2b029",
    "lite/native_batch_http.cpp": "1df9a5dffdc544cb922d466e63cf393d7174b6a9fc2e69c08b05c2c74949b661",
    "lite/native_batch_http.h": "f36b595445229423cf5f5c7da4bf59616639746dc81e9715218cdfaa20149247",
    "lite/native_batch.h": "e411373c6cf6faf0eca04ab966b4912a28f60de2f5840464fdefadbe922d17c4",
    "lite/native_streams.h": "3e4fc176188b321dadd6b56ea7b54d616dc9cfd1db26c0415e135039ab0f09f6",
    "lite/network_config.h": "d9fdfa814561999548a4c7e8455a1b36fd3b494521aebbf4e5e6c6f5d145f078",
    "lite/sdk_http_response.h": "63f8aaaf40d83ce90d8fbffc3b0dcc94debc088d843646e3fa95ac0945208b57",
    "lite/storefront_ids.inc": "789fa2b1852e01e9c88dae4026b2565b1e74f8e3d332d4df86e32a11c967c170",
    "lite/token_cache_io.h": "b7d11718735b4d91714a1f83874c628697d089429a05836be57407995179b027",
    "lite/token_diagnostics.h": "cfbf4d6f64fbd5a54b9826a4661d951420d1283001ed4ab5c23e0490edc6f876",
    "lite/tokens.cpp": "24aad0f9a42d58cebfe1b49248aab530c581c3293d990585f1d4dafcbe390247",
}

ARM64_FILES = {
    "import.h": "8dcd9e4a08ac800d76fdd0f23b2a9c432e829948bdb989ba6b397636746df642",
    "lite/arm64_sret.S": "110d25533bce656f915fc293145194da5b49b14f01f12b63f3304cbfc50e9f56",
    "lite/playback.cpp": "eebaf9367ca34c72a2ee1fffbc2eb02160ac69b60562672e6803d700bef26019",
}


def fetch(path: str, digest: str, rev: str) -> None:
    target = OUT / path
    if target.is_file() and hashlib.sha256(target.read_bytes()).hexdigest() == digest:
        return
    url = f"https://raw.githubusercontent.com/Andrew05213/wrapper/{rev}/{path}"
    with urlopen(url, timeout=60) as response:
        data = response.read(16 * 1024 * 1024 + 1)
    if len(data) > 16 * 1024 * 1024 or hashlib.sha256(data).hexdigest() != digest:
        raise SystemExit(f"Wrapper Lite source mismatch: {path}")
    target.parent.mkdir(parents=True, exist_ok=True)
    with NamedTemporaryFile(dir=target.parent, delete=False) as tmp:
        tmp.write(data)
        temp = Path(tmp.name)
    try:
        temp.replace(target)
    except Exception:
        temp.unlink(missing_ok=True)
        raise


def replace_once(text: str, old: str, new: str) -> str:
    if text.count(old) != 1:
        raise SystemExit(f"Wrapper Lite source changed: {old[:60]!r}")
    return text.replace(old, new, 1)


def patch_lite_main() -> None:
    path = OUT / "lite" / "lite_main.cpp"
    text = path.read_text(encoding="utf-8")
    if "AMDL_ANDROID_NATIVE_SERVICE_V1" in text:
        return
    marker = 'static std::string g_ca_bundle;'
    text = replace_once(text, marker, marker + "\n#ifndef AMDL_ANDROID_NATIVE_SERVICE_V1\n#define AMDL_ANDROID_NATIVE_SERVICE_V1\nextern \"C\" bool g_amdl_sdk_initialized;\nstatic bool g_native_service = false;\nstatic std::string g_amdl_capability;\n#endif")
    anchor = "/* ---- b64 encode (for ctx/state) ---- */"
    text = replace_once(text, anchor, '#include "native_service.h"\n\n' + anchor)
    arg_anchor = '        else if (arg == "--code-from-file") g_code_from_file = true;'
    text = replace_once(text, arg_anchor, arg_anchor + '\n        else if (arg == "--native-service") g_native_service = true;')
    text = replace_once(text, "int main(int argc, char* argv[]) {", 'extern "C" int amdl_lite_main(int argc, char* argv[]) {')
    init_old = """    const auto sdk_start = std::chrono::steady_clock::now();
    install_hooks();
    g_resolved_device_info = resolve_device_info(""); /* no username in service mode */
    set_device_info(g_resolved_device_info.c_str());
    g_reqCtx = init_ctx();
    setup_services();"""
    init_new = """    const auto sdk_start = std::chrono::steady_clock::now();
    if (!g_amdl_sdk_initialized) {
        install_hooks();
        g_resolved_device_info = resolve_device_info(""); /* no username in service mode */
        set_device_info(g_resolved_device_info.c_str());
        g_reqCtx = init_ctx();
        g_amdl_sdk_initialized = true;
    }
    setup_services();"""
    text = replace_once(text, init_old, init_new)
    tcp_old = "    svr.set_tcp_nodelay(true);"
    tcp_new = """    svr.set_tcp_nodelay(true);

    if (g_native_service) {
        svr.set_pre_routing_handler([](const httplib::Request& req, httplib::Response& res) {
            if (g_amdl_capability.empty() ||
                req.get_header_value("X-AMDL-Capability") != g_amdl_capability) {
                res.status = 404;
                res.set_content(json_error(404, "not found"), "application/json");
                return httplib::Server::HandlerResponse::Handled;
            }
            return httplib::Server::HandlerResponse::Unhandled;
        });
    }"""
    text = replace_once(text, tcp_old, tcp_new)
    status_old = '    svr.Get("/status", handle_status);'
    status_new = status_old + '\n\n    if (g_native_service) native_routes(svr);'
    text = replace_once(text, status_old, status_new)
    text += """

extern "C" void amdl_lite_set_capability(const char* value) {
    g_amdl_capability = value ? value : "";
}

extern "C" void amdl_lite_stop_service() {
    g_refresh_stop.store(true);
    if (g_svr) g_svr->stop();
}
"""
    path.write_text(text, encoding="utf-8", newline="\n")


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    for name, digest in WORK_FILES.items():
        target = OUT / name
        if name == "lite/lite_main.cpp" and target.is_file():
            existing = target.read_text(encoding="utf-8", errors="ignore")
            if "AMDL_ANDROID_NATIVE_SERVICE_V1" in existing:
                continue
        fetch(name, digest, WORK_REV)
    for name, digest in ARM64_FILES.items():
        fetch(name, digest, ARM64_REV)
    patch_lite_main()
    print(f"Verified {len(WORK_FILES) + len(ARM64_FILES)} Wrapper Lite files and patched lite_main.cpp")


if __name__ == "__main__":
    main()
