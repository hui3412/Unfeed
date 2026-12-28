#include <jni.h>
#include "transcribe.h"

static std::atomic<bool> g_cancel{false};
static void quiet(ggml_log_level, const char *, void *) {}

static std::string str(JNIEnv *env, jstring s) {
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c);
    env->ReleaseStringUTFChars(s, c);
    return out;
}

extern "C" JNIEXPORT jlong JNICALL Java_app_unfeed_transcribe_Whisper_open(JNIEnv *env, jobject, jstring path) {
    whisper_log_set(quiet, nullptr);
    whisper_context_params p = whisper_context_default_params();
    p.use_gpu = false;
    return reinterpret_cast<jlong>(whisper_init_from_file_with_params(str(env, path).c_str(), p));
}

extern "C" JNIEXPORT void JNICALL Java_app_unfeed_transcribe_Whisper_close(JNIEnv *, jobject, jlong ctx) {
    whisper_free(reinterpret_cast<whisper_context *>(ctx));
}

extern "C" JNIEXPORT void JNICALL Java_app_unfeed_transcribe_Whisper_cancel(JNIEnv *, jobject, jboolean on) { g_cancel = on; }

// Returns UTF-8 bytes "language\ntext", or null. Bytes, because JNI strings can't hold every emoji.
extern "C" JNIEXPORT jbyteArray JNICALL Java_app_unfeed_transcribe_Whisper_run(
        JNIEnv *env, jobject, jlong ctx, jfloatArray pcm, jint threads, jstring allowed, jboolean translate) {
    jfloat *data = env->GetFloatArrayElements(pcm, nullptr);
    ChunkResult r = transcribe_chunk(reinterpret_cast<whisper_context *>(ctx), data, env->GetArrayLength(pcm), threads,
                                     str(env, allowed), translate, &g_cancel);
    env->ReleaseFloatArrayElements(pcm, data, JNI_ABORT);
    if (!r.ok) return nullptr;
    const std::string s = r.language + "\n" + r.text;
    jbyteArray out = env->NewByteArray((jsize) s.size());
    env->SetByteArrayRegion(out, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
    return out;
}
