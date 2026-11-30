#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
#include <stdio.h>
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libavutil/channel_layout.h>
#include <libavutil/samplefmt.h>
#include <libavutil/error.h>
#include <libswresample/swresample.h>

typedef struct {
    AVFormatContext *input;
    AVCodecContext *codec;
    AVPacket *packet;
    AVFrame *frame;
    SwrContext *resampler;
    int stream, input_end, decoder_end, pending, output_format, bytes_per_sample;
    int rate, channels;
    int64_t position, first, last;
} simo_decoder;

typedef struct { SwrContext *swr; int in_channels, in_bytes, out_channels, out_bytes, in_rate, out_rate; } simo_resampler;
static void fail(JNIEnv *env, const char *message, int code) {
    char detail[256], error[128]; av_strerror(code, error, sizeof(error));
    snprintf(detail, sizeof(detail), "%s: %s", message, error);
    jclass type = (*env)->FindClass(env, "java/io/IOException"); if (type) (*env)->ThrowNew(env, type, detail);
}
static void close_decoder(simo_decoder *s) {
    if (!s) return; swr_free(&s->resampler); av_frame_free(&s->frame); av_packet_free(&s->packet);
    avcodec_free_context(&s->codec); avformat_close_input(&s->input); free(s);
}
static int receive(simo_decoder *s) {
    while (1) {
        int result = avcodec_receive_frame(s->codec, s->frame);
        if (result == 0 || result == AVERROR_EOF) return result;
        if (result != AVERROR(EAGAIN)) return result;
        if (s->input_end) return AVERROR_EOF;
        while ((result = av_read_frame(s->input, s->packet)) >= 0) {
            if (s->packet->stream_index == s->stream) break;
            av_packet_unref(s->packet);
        }
        if (result == AVERROR_EOF) { s->input_end = 1; result = avcodec_send_packet(s->codec, NULL); }
        else if (result >= 0) { result = avcodec_send_packet(s->codec, s->packet); av_packet_unref(s->packet); }
        if (result < 0 && result != AVERROR_EOF) return result;
    }
}
static enum AVSampleFormat encoding_format(int encoding) {
    switch (encoding) { case 0: return AV_SAMPLE_FMT_U8; case 1: return AV_SAMPLE_FMT_S16;
        case 3: return AV_SAMPLE_FMT_S32; case 4: return AV_SAMPLE_FMT_FLT; case 5: return AV_SAMPLE_FMT_DBL; default: return AV_SAMPLE_FMT_NONE; }
}
static int format_encoding(enum AVSampleFormat format) {
    switch (format) { case AV_SAMPLE_FMT_U8: return 0; case AV_SAMPLE_FMT_S16: return 1;
        case AV_SAMPLE_FMT_S32: return 3; case AV_SAMPLE_FMT_FLT: return 4; case AV_SAMPLE_FMT_DBL: return 5; default: return -1; }
}
JNIEXPORT jlong JNICALL Java_io_github_reyanna_simo_mediaexport_MediaNative_open(JNIEnv *env, jobject object, jstring path, jlong start_ms, jlong end_ms) {
    (void)object; simo_decoder *s = calloc(1, sizeof(*s)); if (!s) { fail(env, "Audio allocation failed", AVERROR(ENOMEM)); return 0; }
    const char *source = (*env)->GetStringUTFChars(env, path, NULL); if (!source) { free(s); return 0; }
    int result = avformat_open_input(&s->input, source, NULL, NULL); (*env)->ReleaseStringUTFChars(env, path, source);
    if (result < 0) goto error;
    if ((result = avformat_find_stream_info(s->input, NULL)) < 0) goto error;
    const AVCodec *decoder = NULL; s->stream = av_find_best_stream(s->input, AVMEDIA_TYPE_AUDIO, -1, -1, &decoder, 0);
    if (s->stream < 0) { result = s->stream; goto error; }
    s->codec = avcodec_alloc_context3(decoder); s->packet = av_packet_alloc(); s->frame = av_frame_alloc();
    if (!s->codec || !s->packet || !s->frame) { result = AVERROR(ENOMEM); goto error; }
    if ((result = avcodec_parameters_to_context(s->codec, s->input->streams[s->stream]->codecpar)) < 0) goto error;
    if ((result = avcodec_open2(s->codec, decoder, NULL)) < 0) goto error;
    if ((result = receive(s)) < 0) goto error;
    s->pending = 1; s->rate = s->frame->sample_rate; s->channels = s->frame->ch_layout.nb_channels;
    s->output_format = av_get_packed_sample_fmt(s->frame->format);
    s->bytes_per_sample = av_get_bytes_per_sample(s->output_format);
    if (s->rate <= 0 || s->channels <= 0 || s->channels > 32 || format_encoding(s->output_format) < 0) { result = AVERROR(EINVAL); goto error; }
    s->first = av_rescale(start_ms, s->rate, 1000); s->last = end_ms < 0 ? INT64_MAX : av_rescale(end_ms, s->rate, 1000);
    if (s->first < 0 || s->last <= s->first) { result = AVERROR(EINVAL); goto error; }
    result = swr_alloc_set_opts2(&s->resampler, &s->frame->ch_layout, s->output_format, s->rate,
        &s->frame->ch_layout, s->frame->format, s->rate, 0, NULL);
    if (result < 0 || (result = swr_init(s->resampler)) < 0) goto error;
    return (jlong)(intptr_t)s;
error: fail(env, "Cannot decode local audio", result); close_decoder(s); return 0;
}
JNIEXPORT jintArray JNICALL Java_io_github_reyanna_simo_mediaexport_MediaNative_info(JNIEnv *env, jobject object, jlong handle) {
    (void)object; simo_decoder *s = (simo_decoder *)(intptr_t)handle; if (!s) { fail(env, "Decoder closed", AVERROR(EINVAL)); return NULL; }
    jint values[] = {s->rate, s->channels, format_encoding(s->output_format)};
    jintArray result = (*env)->NewIntArray(env, 3); if (result) (*env)->SetIntArrayRegion(env, result, 0, 3, values); return result;
}
JNIEXPORT jlong JNICALL Java_io_github_reyanna_simo_mediaexport_MediaNative_duration(JNIEnv *env, jobject object, jlong handle) {
    (void)env; (void)object; simo_decoder *s = (simo_decoder *)(intptr_t)handle; if (!s) return -1;
    AVStream *stream = s->input->streams[s->stream];
    if (stream->duration != AV_NOPTS_VALUE) return av_rescale_q(stream->duration, stream->time_base, (AVRational){1, 1000});
    return s->input->duration == AV_NOPTS_VALUE ? -1 : av_rescale(s->input->duration, 1000, AV_TIME_BASE);
}
JNIEXPORT jbyteArray JNICALL Java_io_github_reyanna_simo_mediaexport_MediaNative_read(JNIEnv *env, jobject object, jlong handle, jobject cancellation) {
    (void)object; simo_decoder *s = (simo_decoder *)(intptr_t)handle;
    if (!s) { fail(env, "Decoder closed", AVERROR(EINVAL)); return NULL; }
    jclass type = (*env)->GetObjectClass(env, cancellation);
    jmethodID cancelled = (*env)->GetMethodID(env, type, "isCancelled", "()Z");
    while (!s->decoder_end && s->position < s->last) {
        if (!cancelled || (*env)->CallBooleanMethod(env, cancellation, cancelled) || (*env)->ExceptionCheck(env)) {
            if (!(*env)->ExceptionCheck(env)) fail(env, "Audio decode cancelled", AVERROR_EXIT); return NULL;
        }
        int result = 0;
        if (!s->pending) result = receive(s);
        s->pending = 0;
        if (result == AVERROR_EOF) { s->decoder_end = 1; return NULL; }
        if (result < 0) { fail(env, "Incomplete audio stream", result); return NULL; }
        if (s->frame->sample_rate != s->rate || s->frame->ch_layout.nb_channels != s->channels) { fail(env, "Audio format changed", AVERROR(EINVAL)); return NULL; }
        int capacity = swr_get_out_samples(s->resampler, s->frame->nb_samples);
        uint8_t *output = NULL;
        result = av_samples_alloc(&output, NULL, s->channels, capacity, s->output_format, 0);
        if (result < 0) { fail(env, "PCM allocation failed", result); return NULL; }
        result = swr_convert(s->resampler, &output, capacity, (const uint8_t **)s->frame->extended_data, s->frame->nb_samples);
        av_frame_unref(s->frame);
        if (result < 0) { av_freep(&output); fail(env, "PCM conversion failed", result); return NULL; }
        int64_t first = s->first > s->position ? s->first - s->position : 0;
        int64_t last = s->last - s->position < result ? s->last - s->position : result;
        s->position += result;
        if (last > first) {
            int frame_bytes = s->channels * s->bytes_per_sample;
            int length = (int)(last - first) * frame_bytes;
            jbyteArray bytes = (*env)->NewByteArray(env, length);
            if (bytes) (*env)->SetByteArrayRegion(env, bytes, 0, length, (const jbyte *)(output + first * frame_bytes));
            av_freep(&output); return bytes;
        }
        av_freep(&output);
    }
    return NULL;
}
JNIEXPORT void JNICALL Java_io_github_reyanna_simo_mediaexport_MediaNative_close(JNIEnv *env, jobject object, jlong handle) {
    (void)env; (void)object; close_decoder((simo_decoder *)(intptr_t)handle);
}
JNIEXPORT jlong JNICALL Java_io_github_reyanna_simo_mediaexport_MediaNative_createResampler(JNIEnv *env, jobject object, jint in_rate, jint in_channels, jint in_encoding, jint out_rate, jint out_channels, jint out_encoding) {
    (void)object; simo_resampler *s = calloc(1, sizeof(*s)); if (!s) { fail(env, "Resampler allocation failed", AVERROR(ENOMEM)); return 0; }
    enum AVSampleFormat in_format = encoding_format(in_encoding), out_format = encoding_format(out_encoding);
    AVChannelLayout in_layout, out_layout; av_channel_layout_default(&in_layout, in_channels); av_channel_layout_default(&out_layout, out_channels);
    int result = swr_alloc_set_opts2(&s->swr, &out_layout, out_format, out_rate, &in_layout, in_format, in_rate, 0, NULL);
    av_channel_layout_uninit(&in_layout); av_channel_layout_uninit(&out_layout);
    // The iOS merger explicitly duplicates mono to left and right at unity gain.
    if (result >= 0 && in_channels == 1 && out_channels == 2) { const double matrix[] = {1.0, 1.0}; result = swr_set_matrix(s->swr, matrix, 1); }
    if (result >= 0) result = swr_init(s->swr);
    if (result < 0) { swr_free(&s->swr); free(s); fail(env, "Resampler configuration failed", result); return 0; }
    s->in_channels = in_channels; s->out_channels = out_channels; s->in_bytes = av_get_bytes_per_sample(in_format); s->out_bytes = av_get_bytes_per_sample(out_format);
    s->in_rate = in_rate; s->out_rate = out_rate; return (jlong)(intptr_t)s;
}
JNIEXPORT jbyteArray JNICALL Java_io_github_reyanna_simo_mediaexport_MediaNative_resample(JNIEnv *env, jobject object, jlong handle, jbyteArray pcm) {
    (void)object; simo_resampler *s = (simo_resampler *)(intptr_t)handle; if (!s) { fail(env, "Resampler closed", AVERROR(EINVAL)); return NULL; }
    int length = pcm ? (*env)->GetArrayLength(env, pcm) : 0;
    if (length % (s->in_channels * s->in_bytes)) { fail(env, "Invalid PCM frames", AVERROR(EINVAL)); return NULL; }
    int frames = length / (s->in_channels * s->in_bytes);
    int capacity = swr_get_out_samples(s->swr, frames);
    if (capacity < 1) capacity = 256;
    uint8_t *output = av_malloc((size_t)capacity * s->out_channels * s->out_bytes);
    if (!output) { fail(env, "Resampler allocation failed", AVERROR(ENOMEM)); return NULL; }
    jbyte *input = pcm ? (*env)->GetByteArrayElements(env, pcm, NULL) : NULL;
    if (pcm && !input) { av_free(output); return NULL; }
    int count = swr_convert(s->swr, &output, capacity, input ? (const uint8_t **)&input : NULL, frames);
    if (input) (*env)->ReleaseByteArrayElements(env, pcm, input, JNI_ABORT);
    if (count < 0) { av_free(output); fail(env, "Resampling failed", count); return NULL; }
    int bytes = count * s->out_channels * s->out_bytes;
    jbyteArray result = (*env)->NewByteArray(env, bytes); if (result && bytes) (*env)->SetByteArrayRegion(env, result, 0, bytes, (const jbyte *)output);
    av_free(output); return result;
}
JNIEXPORT void JNICALL Java_io_github_reyanna_simo_mediaexport_MediaNative_closeResampler(JNIEnv *env, jobject object, jlong handle) {
    (void)env; (void)object; simo_resampler *s = (simo_resampler *)(intptr_t)handle; if (s) { swr_free(&s->swr); free(s); }
}

// Stream-copy the original first video/audio streams, matching the iOS AVI bridge.
JNIEXPORT void JNICALL Java_io_github_reyanna_simo_mediaexport_MediaNative_remuxAvi(JNIEnv *env, jobject object, jstring input_path, jstring output_path, jobject cancellation) {
    (void)object; AVFormatContext *input = NULL, *output = NULL; AVPacket *packet = NULL;
    const char *source = (*env)->GetStringUTFChars(env, input_path, NULL); if (!source) return;
    const char *destination = (*env)->GetStringUTFChars(env, output_path, NULL); if (!destination) { (*env)->ReleaseStringUTFChars(env, input_path, source); return; }
    jclass cancellation_type = (*env)->GetObjectClass(env, cancellation);
    jmethodID cancelled = (*env)->GetMethodID(env, cancellation_type, "isCancelled", "()Z");
    int streams[2], mapped[2] = {-1, -1};
    int result = avformat_open_input(&input, source, av_find_input_format("avi"), NULL);
    if (result < 0) goto done;
    input->flags |= AVFMT_FLAG_GENPTS;
    if ((result = avformat_find_stream_info(input, NULL)) < 0) goto done;
    streams[0] = av_find_best_stream(input, AVMEDIA_TYPE_VIDEO, -1, -1, NULL, 0);
    streams[1] = av_find_best_stream(input, AVMEDIA_TYPE_AUDIO, -1, -1, NULL, 0);
    if (streams[0] < 0) { result = AVERROR_STREAM_NOT_FOUND; goto done; }
    if ((result = avformat_alloc_output_context2(&output, NULL, "mov", destination)) < 0) goto done;
    for (int i = 0; i < 2; ++i) {
        if (streams[i] < 0) continue;
        AVStream *from = input->streams[streams[i]], *to = avformat_new_stream(output, NULL);
        if (!to) { result = AVERROR(ENOMEM); goto done; }
        if ((result = avcodec_parameters_copy(to->codecpar, from->codecpar)) < 0) goto done;
        to->codecpar->codec_tag = 0; to->time_base = from->time_base; to->avg_frame_rate = from->avg_frame_rate; mapped[i] = to->index;
    }
    if ((result = avio_open(&output->pb, destination, AVIO_FLAG_WRITE)) < 0) goto done;
    if ((result = avformat_write_header(output, NULL)) < 0) goto done;
    packet = av_packet_alloc(); if (!packet) { result = AVERROR(ENOMEM); goto done; }
    while ((result = av_read_frame(input, packet)) >= 0) {
        if (!cancelled || (*env)->CallBooleanMethod(env, cancellation, cancelled) || (*env)->ExceptionCheck(env)) { result = AVERROR_EXIT; goto done; }
        int i = packet->stream_index == streams[0] ? 0 : packet->stream_index == streams[1] ? 1 : -1;
        if (i >= 0) {
            av_packet_rescale_ts(packet, input->streams[streams[i]]->time_base, output->streams[mapped[i]]->time_base);
            packet->stream_index = mapped[i]; packet->pos = -1;
            if ((result = av_interleaved_write_frame(output, packet)) < 0) goto done;
        }
        av_packet_unref(packet);
    }
    if (result == AVERROR_EOF) result = av_write_trailer(output);
done:
    av_packet_free(&packet);
    if (output && output->pb) { int closed = avio_closep(&output->pb); if (result >= 0 && closed < 0) result = closed; }
    avformat_free_context(output); avformat_close_input(&input);
    (*env)->ReleaseStringUTFChars(env, input_path, source); (*env)->ReleaseStringUTFChars(env, output_path, destination);
    if (result < 0 && !(*env)->ExceptionCheck(env)) fail(env, "Cannot remux AVI", result);
}
