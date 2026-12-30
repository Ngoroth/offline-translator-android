#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include "tinyasr.h"
#include "tinylid.h"

#define JNI(name) Java_io_github_ngoroth_offlinetranslator_tinyasr_TinyAsrNative_##name

JNIEXPORT jlong JNICALL JNI(load)(JNIEnv *e, jobject self, jstring path, jstring vad) {
    const char *a = (*e)->GetStringUTFChars(e, path, NULL);
    if (!a) return 0;
    const char *v = (*e)->GetStringUTFChars(e, vad, NULL);
    char error[256];
    tinyasr_models *m = v ? tinyasr_load_file(a, v, error, sizeof(error)) : NULL;
    if (v) (*e)->ReleaseStringUTFChars(e, vad, v);
    (*e)->ReleaseStringUTFChars(e, path, a);
    if (m) tinyasr_set_threads(m, 4);
    return (jlong)(intptr_t)m;
}

JNIEXPORT jlong JNICALL JNI(loadLid)(JNIEnv *e, jobject self, jbyteArray bytes) {
    jsize n = (*e)->GetArrayLength(e, bytes);
    jbyte *data = (*e)->GetByteArrayElements(e, bytes, NULL);
    if (!data) return 0;
    TinylidModel *lid = tinylid_load((const uint8_t *)data, n);
    (*e)->ReleaseByteArrayElements(e, bytes, data, JNI_ABORT);
    if (lid) tinylid_set_threads(lid, 4);
    return (jlong)(intptr_t)lid;
}

JNIEXPORT jint JNICALL JNI(direction)(JNIEnv *e, jobject self, jlong ptr, jfloatArray samples, jstring pair) {
    jsize n = (*e)->GetArrayLength(e, samples);
    const char *names = (*e)->GetStringUTFChars(e, pair, NULL);
    if (!names) return -1;
    jfloat *data = (*e)->GetFloatArrayElements(e, samples, NULL);
    int result = -1;
    if (data) {
        char lang[32] = {0}; float p;
        int status = tinylid_detect((TinylidModel *)(intptr_t)ptr, data, n, names, lang, sizeof(lang), &p);
        (*e)->ReleaseFloatArrayElements(e, samples, data, JNI_ABORT);
        const char *comma = strchr(names, ',');
        if (status == 0) result = 0;
        if (status == 1 && comma) {
            if (strlen(lang) == (size_t)(comma - names) && !strncmp(names, lang, strlen(lang))) result = 1;
            if (!strcmp(comma + 1, lang)) result = 2;
        }
    }
    (*e)->ReleaseStringUTFChars(e, pair, names);
    return result;
}

// Preserve standard UTF-8, including characters outside the BMP. Each line is an array of timed words.
JNIEXPORT jbyteArray JNICALL JNI(decode)(JNIEnv *e, jobject self, jlong ptr, jfloatArray samples, jstring language) {
    jsize n = (*e)->GetArrayLength(e, samples);
    const char *lang = (*e)->GetStringUTFChars(e, language, NULL);
    if (!lang) return NULL;
    char error[256];
    tinyasr_file *f = tinyasr_file_new((tinyasr_models *)(intptr_t)ptr, lang, 4, error, sizeof(error));
    (*e)->ReleaseStringUTFChars(e, language, lang);
    if (!f) return NULL;
    jbyteArray out = NULL;
    const size_t limit = 1024 * 1024;
    size_t capacity = 0;
    char *buf = NULL;
    jfloat *data = (*e)->GetFloatArrayElements(e, samples, NULL);
    if (!data) goto done;
    tinyasr_file_push(f, data, n);
    (*e)->ReleaseFloatArrayElements(e, samples, data, JNI_ABORT);
    size_t size = 0;
    for (int pass = 0; pass < 2; pass++) {
        if (pass) tinyasr_file_finish(f);
        const char *part;
        while ((part = tinyasr_file_next(f))) {
            size_t len = strlen(part);
            if (len >= limit - size) goto done;
            const size_t needed = size + len + 1;
            if (needed > capacity) {
                capacity = capacity ? capacity : 4096;
                while (capacity < needed) capacity *= 2;
                char *grown = realloc(buf, capacity);
                if (!grown) goto done;
                buf = grown;
            }
            memcpy(buf + size, part, len); size += len;
            buf[size++] = '\n';
        }
    }
    out = (*e)->NewByteArray(e, (jsize)size);
    if (out && size) (*e)->SetByteArrayRegion(e, out, 0, (jsize)size, (jbyte *)buf);
done:
    free(buf);
    tinyasr_file_free(f);
    return out;
}

JNIEXPORT void JNICALL JNI(release)(JNIEnv *e, jobject self, jlong ptr, jlong lid) {
    if (ptr) tinyasr_free((tinyasr_models *)(intptr_t)ptr);
    if (lid) tinylid_free((TinylidModel *)(intptr_t)lid);
}

// Partial results live only while the source cut is open. The final pass uses the complete recording.
JNIEXPORT jlong JNICALL JNI(startDraft)(JNIEnv *e, jobject self, jlong model, jstring language) {
    const char *lang = (*e)->GetStringUTFChars(e, language, NULL);
    if (!lang) return 0;
    char error[256];
    tinyasr_session *s = tinyasr_session_new((tinyasr_models *)(intptr_t)model, lang, NULL, 4, 0, error, sizeof(error));
    (*e)->ReleaseStringUTFChars(e, language, lang);
    return (jlong)(intptr_t)s;
}

JNIEXPORT jbyteArray JNICALL JNI(pushDraft)(JNIEnv *e, jobject self, jlong handle, jfloatArray samples) {
    jsize n = (*e)->GetArrayLength(e, samples);
    if (!handle || n <= 0 || n > 240000) return NULL;
    jfloat *data = (*e)->GetFloatArrayElements(e, samples, NULL);
    if (!data) return NULL;
    const char *events = tinyasr_session_push((tinyasr_session *)(intptr_t)handle, data, n);
    (*e)->ReleaseFloatArrayElements(e, samples, data, JNI_ABORT);
    if (!events) return NULL;
    size_t length = strlen(events);
    if (length > 1024 * 1024) return NULL;
    jbyteArray out = (*e)->NewByteArray(e, (jsize)length);
    if (out) (*e)->SetByteArrayRegion(e, out, 0, (jsize)length, (const jbyte *)events);
    return out;
}

JNIEXPORT void JNICALL JNI(discardDraft)(JNIEnv *e, jobject self, jlong handle) {
    if (handle) tinyasr_session_free((tinyasr_session *)(intptr_t)handle);
}

extern _Bool capture_prepare(const uint8_t *bytes, size_t size);
extern void *capture_open(void);
extern float capture_score(void *state, const float *frame);
extern void capture_close(void *state);

JNIEXPORT jboolean JNICALL JNI(prepareVad)(JNIEnv *e, jobject self, jbyteArray weights) {
    jsize size = (*e)->GetArrayLength(e, weights);
    jbyte *bytes = (*e)->GetByteArrayElements(e, weights, NULL);
    if (!bytes) return JNI_FALSE;
    jboolean ready = capture_prepare((const uint8_t *)bytes, size);
    (*e)->ReleaseByteArrayElements(e, weights, bytes, JNI_ABORT);
    return ready;
}

JNIEXPORT jlong JNICALL JNI(openVad)(JNIEnv *e, jobject self) {
    return (jlong)(intptr_t)capture_open();
}

JNIEXPORT jfloat JNICALL JNI(scoreVad)(JNIEnv *e, jobject self, jlong handle, jfloatArray window) {
    if (!handle || (*e)->GetArrayLength(e, window) != 576) return -1.f;
    // TinyASR already retains the preceding 64 samples in the per-stream state.
    float frame[512];
    (*e)->GetFloatArrayRegion(e, window, 64, 512, frame);
    if ((*e)->ExceptionCheck(e)) return -1.f;
    return capture_score((void *)(intptr_t)handle, frame);
}

JNIEXPORT void JNICALL JNI(closeVad)(JNIEnv *e, jobject self, jlong handle) {
    if (handle) capture_close((void *)(intptr_t)handle);
}
