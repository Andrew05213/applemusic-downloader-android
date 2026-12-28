#pragma once
// Included by the pinned Wrapper Lite lite_main.cpp after its private helpers.
// The outer server rejects requests without the per-process capability first.
extern bool native_decrypt(const std::string&, const std::string&, const std::string&,
                           const std::string&, std::string&);
extern void native_decrypt_close(const std::string&);

static void native_routes(httplib::Server& server) {
    server.Post("/native/decrypt", [](const httplib::Request& req, httplib::Response& res) {
        if (!g_native_service || req.remote_addr != "127.0.0.1") { res.status = 404; return; }
        auto stream = req.get_header_value("X-AMDL-Stream");
        auto adam = req.get_param_value("adamId");
        auto uri = req.get_param_value("uri");
        if (stream.size() != 32 || adam.empty() || adam.size() > 20 || uri.size() > 2048 ||
            uri.find("skd://itunes.apple.com/") != 0 || req.body.empty() ||
            req.body.size() > (1 << 20) || req.body.size() % 16) {
            res.status = 400;
            return;
        }
        for (char c : stream) if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
            res.status = 400;
            return;
        }
        for (char c : adam) if (c < '0' || c > '9') { res.status = 400; return; }
        std::string output;
        if (!native_decrypt(stream, adam, uri, req.body, output)) { res.status = 502; return; }
        res.set_header("Cache-Control", "no-store");
        res.set_content(output, "application/octet-stream");
    });
    server.Delete("/native/decrypt", [](const httplib::Request& req, httplib::Response& res) {
        if (!g_native_service || req.remote_addr != "127.0.0.1") { res.status = 404; return; }
        native_decrypt_close(req.get_header_value("X-AMDL-Stream"));
        res.set_content("{}", "application/json");
    });
}
