/* Cầu JNI cho core/speech/OfflineVoice.kt: uccharan đổi chữ sang âm, engine Chotu-TTS hoặc mesm-tts đổi âm sang tiếng.
 * Mọi hàm chạy trên đúng một luồng (Kotlin lo việc đó); lỗi trả NULL/0 để app lùi về giọng của máy. */
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "engine.h"
#include "mesm.h"
#include "uccharan.h"

#define VOICE_BYTES (224 * sizeof(float))
#define FN(name) JNICALL Java_com_thanhnb_hocmoingay_core_speech_ChotuNative_##name

typedef struct {
    UccharanPhonemizer* g2p;
    Eng* eng;
    void* weights;
} Tts;

static void tts_free(Tts* t)
{
    if (!t) return;
    if (t->eng) eng_close(t->eng);
    if (t->g2p) uccharan_free(t->g2p);
    free(t->weights);
    free(t);
}

JNIEXPORT jlong FN(open)(JNIEnv* env, jobject self, jbyteArray weights, jobjectArray packs)
{
    (void)self;
    Tts* t = calloc(1, sizeof *t);
    if (!t) return 0;
    jsize n = (*env)->GetArrayLength(env, weights);
    if ((size_t)n != g_weight_size || posix_memalign(&t->weights, 64, (size_t)n)) goto fail;
    (*env)->GetByteArrayRegion(env, weights, 0, n, t->weights);
    t->eng = eng_open(t->weights, (size_t)n);
    if (!t->eng || eng_bytes(t->eng, g_fed_values[1]) != (int)VOICE_BYTES) goto fail;
    t->g2p = uccharan_new();
    for (jsize i = 0; i < (*env)->GetArrayLength(env, packs); i++) {
        jbyteArray pack = (*env)->GetObjectArrayElement(env, packs, i);
        jbyte* data = (*env)->GetByteArrayElements(env, pack, NULL);
        if (!data) goto fail;
        int32_t r = uccharan_load_pack(t->g2p, (const uint8_t*)data, (uintptr_t)(*env)->GetArrayLength(env, pack));
        (*env)->ReleaseByteArrayElements(env, pack, data, JNI_ABORT);
        (*env)->DeleteLocalRef(env, pack);
        if (r) goto fail;
    }
    return (jlong)(intptr_t)t;
fail:
    tts_free(t);
    return 0;
}

/* text và kết quả là UTF-8 thật (không phải "modified UTF-8" của JNI); text phải kết thúc bằng byte 0. */
JNIEXPORT jbyteArray FN(phonemize)(JNIEnv* env, jobject self, jlong h, jbyteArray text, jboolean british)
{
    (void)self;
    Tts* t = (Tts*)(intptr_t)h;
    jbyte* s = (*env)->GetByteArrayElements(env, text, NULL);
    if (!s) return NULL;
    char* ipa = uccharan_phonemize(t->g2p, (const char*)s, british ? "en-gb" : "en-us", "kokoro", 0);
    (*env)->ReleaseByteArrayElements(env, text, s, JNI_ABORT);
    if (!ipa) return NULL;
    jsize n = (jsize)strlen(ipa);
    jbyteArray out = (*env)->NewByteArray(env, n);
    if (out) (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte*)ipa);
    uccharan_string_free(ipa);
    return out;
}

/* Bắt đầu câu mới: nạp giọng, xoá trạng thái câu trước. */
JNIEXPORT jboolean FN(begin)(JNIEnv* env, jobject self, jlong h, jbyteArray voice)
{
    (void)self;
    Tts* t = (Tts*)(intptr_t)h;
    if ((*env)->GetArrayLength(env, voice) != (jsize)VOICE_BYTES) return JNI_FALSE;
    (*env)->GetByteArrayRegion(env, voice, 0, VOICE_BYTES, eng_data(t->eng, g_fed_values[1]));
    for (int i = 3; i < 12; i++) eng_zero(t->eng, g_fed_values[i]);
    return JNI_TRUE;
}

/* ids gồm `commit` âm cần đọc + vài âm nhìn trước; trả PCM 24 kHz của phần commit. */
JNIEXPORT jfloatArray FN(step)(JNIEnv* env, jobject self, jlong h, jlongArray ids, jint commit)
{
    (void)self;
    Eng* e = ((Tts*)(intptr_t)h)->eng;
    jsize body = (*env)->GetArrayLength(env, ids);
    if (commit < 1 || commit > body || !eng_prepare(e, body)) return NULL;
    (*env)->GetLongArrayRegion(env, ids, 0, body, eng_data(e, g_fed_values[0]));
    *(int64_t*)eng_data(e, g_fed_values[2]) = commit;
    if (!eng_run(e)) return NULL;
    for (int i = 3; i < 12; i++) {
        int from = g_outputs[i - 2], n = eng_bytes(e, from);
        if (n != eng_bytes(e, g_fed_values[i])) return NULL;
        memcpy(eng_data(e, g_fed_values[i]), eng_data(e, from), (size_t)n);
    }
    jsize n = eng_bytes(e, g_outputs[0]) / (jsize)sizeof(float);
    jfloatArray out = (*env)->NewFloatArray(env, n);
    if (out) (*env)->SetFloatArrayRegion(env, out, 0, n, eng_data(e, g_outputs[0]));
    return out;
}

JNIEXPORT jlong FN(mesmOpen)(JNIEnv* env, jobject self, jbyteArray model)
{
    (void)self;
    jbyte* data = (*env)->GetByteArrayElements(env, model, NULL);
    if (!data) return 0;
    Mesm* m = mesm_open(data, (size_t)(*env)->GetArrayLength(env, model));
    (*env)->ReleaseByteArrayElements(env, model, data, JNI_ABORT);
    return (jlong)(intptr_t)m;
}

JNIEXPORT jboolean FN(mesmBegin)(JNIEnv* env, jobject self, jlong h, jintArray ids)
{
    (void)self;
    jint* p = (*env)->GetIntArrayElements(env, ids, NULL);
    if (!p) return JNI_FALSE;
    /* Mầm nhiễu cố định: cùng một câu luôn đọc y như nhau */
    uint32_t n = mesm_begin((Mesm*)(intptr_t)h, p, (uint32_t)(*env)->GetArrayLength(env, ids), 1);
    (*env)->ReleaseIntArrayElements(env, ids, p, JNI_ABORT);
    return n != 0;
}

JNIEXPORT jfloatArray FN(mesmStep)(JNIEnv* env, jobject self, jlong h, jint frames)
{
    (void)self;
    const float* pcm = NULL;
    int32_t n = mesm_step((Mesm*)(intptr_t)h, (uint32_t)frames, &pcm);
    if (n < 0) return NULL;
    jfloatArray out = (*env)->NewFloatArray(env, n);
    if (out && n) (*env)->SetFloatArrayRegion(env, out, 0, n, pcm);
    return out;
}
