#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <limits.h>
#include "lame.h"

typedef struct {
    lame_t encoder;
    int channels;
    int output_rate;
    int finished;
} simo_lame;

static void fail(JNIEnv *env, const char *message) {
    jclass type = (*env)->FindClass(env, "java/io/IOException");
    if (type) (*env)->ThrowNew(env, type, message);
}

static simo_lame *state(JNIEnv *env, jlong handle) {
    simo_lame *value = (simo_lame *)(intptr_t)handle;
    if (!value || !value->encoder) { fail(env, "MP3 encoder is closed"); return NULL; }
    return value;
}

static jbyteArray bytes(JNIEnv *env, const unsigned char *data, int length) {
    if (length < 0) { fail(env, "LAME failed to encode audio"); return NULL; }
    jbyteArray output = (*env)->NewByteArray(env, length);
    if (output && length) (*env)->SetByteArrayRegion(env, output, 0, length, (const jbyte *)data);
    return output;
}

JNIEXPORT jlong JNICALL Java_io_github_reyanna_simo_mediaexport_LameNative_create(JNIEnv *env, jobject object, jint sample_rate, jint channels) {
    (void)object;
    if (sample_rate <= 0 || sample_rate > 384000 || channels < 1 || channels > 2) { fail(env, "MP3 supports mono or stereo audio"); return 0; }
    simo_lame *value = calloc(1, sizeof(simo_lame));
    if (!value) { fail(env, "Cannot allocate MP3 encoder"); return 0; }
    value->encoder = lame_init(); value->channels = channels;
    if (!value->encoder) { free(value); fail(env, "Cannot initialize MP3 encoder"); return 0; }
    const int rates[] = {8000, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000};
    int best = rates[0];
    for (unsigned i = 1; i < sizeof(rates)/sizeof(rates[0]); ++i)
        if (abs(rates[i] - sample_rate) < abs(best - sample_rate)) best = rates[i];
    value->output_rate = best;
    int error = 0;
    error |= lame_set_in_samplerate(value->encoder, sample_rate);
    error |= lame_set_out_samplerate(value->encoder, best);
    error |= lame_set_num_channels(value->encoder, channels);
    error |= lame_set_mode(value->encoder, channels == 1 ? MONO : JOINT_STEREO);
    error |= lame_set_VBR(value->encoder, vbr_default);
    error |= lame_set_VBR_quality(value->encoder, 2);
    error |= lame_set_quality(value->encoder, 2);
    error |= lame_set_findReplayGain(value->encoder, 0);
    error |= lame_set_bWriteVbrTag(value->encoder, 1);
    lame_set_write_id3tag_automatic(value->encoder, 0);
    if (error || lame_init_params(value->encoder) < 0) {
        lame_close(value->encoder); free(value); fail(env, "MP3 encoder configuration failed"); return 0;
    }
    return (jlong)(intptr_t)value;
}

JNIEXPORT jbyteArray JNICALL Java_io_github_reyanna_simo_mediaexport_LameNative_encode(JNIEnv *env, jobject object, jlong handle, jbyteArray pcm) {
    (void)object;
    simo_lame *value = state(env, handle); if (!value) return NULL;
    if (value->finished || !pcm) { fail(env, "MP3 encoder has already finished"); return NULL; }
    jsize length = (*env)->GetArrayLength(env, pcm);
    if (length < 0 || length > 16 * 1024 * 1024 || length % (value->channels * 2)) { fail(env, "Invalid PCM frame data"); return NULL; }
    const int frames = length / (value->channels * 2);
    const int capacity = frames + (frames + 3) / 4 + 7200;
    unsigned char *output = malloc((size_t)capacity);
    if (!output) { fail(env, "Cannot allocate MP3 output buffer"); return NULL; }
    jbyte *input = (*env)->GetByteArrayElements(env, pcm, NULL);
    if (!input) { free(output); return NULL; }
    int count;
    if (value->channels == 2)
        count = lame_encode_buffer_interleaved(value->encoder, (short *)input, frames, output, capacity);
    else
        count = lame_encode_buffer(value->encoder, (short *)input, (short *)input, frames, output, capacity);
    (*env)->ReleaseByteArrayElements(env, pcm, input, JNI_ABORT);
    jbyteArray result = bytes(env, output, count); free(output); return result;
}

JNIEXPORT jbyteArray JNICALL Java_io_github_reyanna_simo_mediaexport_LameNative_flush(JNIEnv *env, jobject object, jlong handle) {
    (void)object;
    simo_lame *value = state(env, handle); if (!value) return NULL;
    if (value->finished) return (*env)->NewByteArray(env, 0);
    unsigned char output[16384];
    int count = lame_encode_flush(value->encoder, output, sizeof(output));
    if (count >= 0) value->finished = 1;
    return bytes(env, output, count);
}

JNIEXPORT jbyteArray JNICALL Java_io_github_reyanna_simo_mediaexport_LameNative_encodeFloat(JNIEnv *env, jobject object, jlong handle, jbyteArray pcm) {
    (void)object; simo_lame *value = state(env, handle); if (!value) return NULL;
    if (value->finished || !pcm) { fail(env, "MP3 encoder has already finished"); return NULL; }
    jsize length = (*env)->GetArrayLength(env, pcm);
    if (length > 16 * 1024 * 1024 || length % (value->channels * 4)) { fail(env, "Invalid floating-point PCM frames"); return NULL; }
    int frames = length / (value->channels * 4), capacity = frames + (frames + 3) / 4 + 7200;
    unsigned char *output = malloc((size_t)capacity); if (!output) { fail(env, "Cannot allocate MP3 output buffer"); return NULL; }
    jbyte *input = (*env)->GetByteArrayElements(env, pcm, NULL); if (!input) { free(output); return NULL; }
    int count = value->channels == 2 ? lame_encode_buffer_interleaved_ieee_float(value->encoder, (const float *)input, frames, output, capacity)
        : lame_encode_buffer_ieee_float(value->encoder, (const float *)input, (const float *)input, frames, output, capacity);
    (*env)->ReleaseByteArrayElements(env, pcm, input, JNI_ABORT);
    jbyteArray result = bytes(env, output, count); free(output); return result;
}

JNIEXPORT jbyteArray JNICALL Java_io_github_reyanna_simo_mediaexport_LameNative_tag(JNIEnv *env, jobject object, jlong handle) {
    (void)object;
    simo_lame *value = state(env, handle); if (!value) return NULL;
    if (!value->finished) { fail(env, "MP3 must be flushed before finalizing its duration tag"); return NULL; }
    unsigned char output[16384];
    size_t count = lame_get_lametag_frame(value->encoder, output, sizeof(output));
    if (!count || count > sizeof(output)) { fail(env, "Cannot write MP3 duration and encoder-padding metadata"); return NULL; }
    return bytes(env, output, (int)count);
}

JNIEXPORT jint JNICALL Java_io_github_reyanna_simo_mediaexport_LameNative_outputSampleRate(JNIEnv *env, jobject object, jlong handle) {
    (void)object; simo_lame *value = state(env, handle); return value ? value->output_rate : 0;
}

JNIEXPORT void JNICALL Java_io_github_reyanna_simo_mediaexport_LameNative_close(JNIEnv *env, jobject object, jlong handle) {
    (void)env; (void)object;
    simo_lame *value = (simo_lame *)(intptr_t)handle;
    if (value) { if (value->encoder) lame_close(value->encoder); value->encoder = NULL; free(value); }
}
