#include <jni.h>
#include <unistd.h>
#include <stdio.h>
#include <string.h>

#if defined(__aarch64__)
#define ABI "arm64-v8a"
#elif defined(__x86_64__)
#define ABI "x86_64"
#else
#error Unsupported probe architecture
#endif

// No subprocesses, external services or shared storage.
JNIEXPORT jstring JNICALL
Java_dev_amdl_probe_MainActivity_probe(JNIEnv *env, jclass cls, jstring file) {
    (void)cls;
    if (getuid() < 10000 || geteuid() != getuid()) return NULL;
    const char *path = (*env)->GetStringUTFChars(env, file, NULL);
    if (!path) return NULL;
    FILE *out = fopen(path, "wb");
    int saved = 0;
    if (out) {
        int written = fputs("m0", out);
        saved = fclose(out) == 0 && written >= 0;
    }
    FILE *in = saved ? fopen(path, "rb") : NULL;
    char data[3] = {0};
    size_t count = in ? fread(data, 1, sizeof(data), in) : 0;
    if (in) fclose(in);
    unlink(path);
    (*env)->ReleaseStringUTFChars(env, file, path);
    if (count != 2 || strcmp(data, "m0") != 0) return NULL;
    long page = sysconf(_SC_PAGESIZE);
    if (page <= 0) return NULL;
    char info[96];
    snprintf(info, sizeof(info), "abi=%s page=%ld uid=app io=ok", ABI, page);
    return (*env)->NewStringUTF(env, info);
}
