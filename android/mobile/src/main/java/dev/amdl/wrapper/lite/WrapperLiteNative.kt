package dev.amdl.wrapper.lite

/** Loaded only in the dedicated :engine process. */
internal object WrapperLiteNative {
    private val loaded: Boolean = try {
        System.loadLibrary("amdl_lite")
        true
    } catch (_: LinkageError) {
        false
    }

    val ready: Boolean get() = loaded

    external fun nativeLogin(owner: Long, baseDir: String, caBundle: String, dns: String): ByteArray
    external fun poll(owner: Long): ByteArray?
    external fun answer(owner: Long, attempt: Long, request: Long, button: Long,
                        ids: LongArray, values: Array<ByteArray>): Int
    external fun cancel(owner: Long)
    external fun start(baseDir: String, caBundle: String, dns: String, port: Int, capability: String): Int
    external fun stop(): Int
    external fun download(baseUrl: String, capability: String, adamId: String, outPath: String): String?
    external fun cancelDownload()
}
