#include <jni.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "lame.h"

#define PCM_FRAMES 4096
typedef struct {
    lame_t lame;
    int channels;
    float pcm[PCM_FRAMES * 2];
} Encoder;

static void fail(JNIEnv *env, const char *message) {
    jclass error = (*env)->FindClass(env, "java/io/IOException");
    if (error != NULL) (*env)->ThrowNew(env, error, message);
}

JNIEXPORT jlong JNICALL
Java_code_name_monkey_retromusic_streaming_downloads_StreamingNativeLame_open(
        JNIEnv *env, jobject unused, jint rate, jint output_rate, jint channels, jint bitrate) {
    (void)unused;
    if (channels < 1 || channels > 2 || rate < 8000 || rate > 192000 ||
        !(bitrate == 64 || bitrate == 96 || bitrate == 128 || bitrate == 192 || bitrate == 256 || bitrate == 320)) {
        fail(env, "Invalid MP3 encoder configuration");
        return 0;
    }
    Encoder *encoder = calloc(1, sizeof(*encoder));
    if (encoder == NULL) { fail(env, "Cannot allocate MP3 encoder"); return 0; }
    encoder->channels = channels;
    encoder->lame = lame_init();
    if (encoder->lame == NULL) { free(encoder); fail(env, "Cannot initialize MP3 encoder"); return 0; }
    lame_set_num_channels(encoder->lame, channels);
    lame_set_in_samplerate(encoder->lame, rate);
    lame_set_out_samplerate(encoder->lame, output_rate);
    lame_set_mode(encoder->lame, channels == 1 ? MONO : JOINT_STEREO);
    lame_set_brate(encoder->lame, bitrate);
    lame_set_VBR(encoder->lame, vbr_off);
    lame_set_quality(encoder->lame, 2);
    lame_set_bWriteVbrTag(encoder->lame, 0);
    lame_set_write_id3tag_automatic(encoder->lame, 0);
    lame_set_findReplayGain(encoder->lame, 0);
    if (lame_init_params(encoder->lame) < 0) {
        lame_close(encoder->lame); free(encoder); fail(env, "Cannot configure MP3 encoder"); return 0;
    }
    return (jlong)(intptr_t)encoder;
}

/* Unaligned little-endian reads are valid on every Android ABI. memcpy also
 * avoids strict-aliasing UB; float PCM never propagates NaN/Infinity to LAME. */
static float sample(const uint8_t *pcm, int encoding) {
    if (encoding == 2) { int16_t value; memcpy(&value, pcm, 2); return value / 32768.0f; }
    if (encoding == 3) return ((int)pcm[0] - 128) / 128.0f;
    if (encoding == 21) {
        int32_t value = ((uint32_t)pcm[0] << 8) | ((uint32_t)pcm[1] << 16) | ((uint32_t)pcm[2] << 24);
        return value / 2147483648.0f;
    }
    if (encoding == 22) { int32_t value; memcpy(&value, pcm, 4); return value / 2147483648.0f; }
    float value; memcpy(&value, pcm, 4);
    return isfinite(value) ? fmaxf(-1.0f, fminf(1.0f, value)) : 0.0f;
}

JNIEXPORT jint JNICALL
Java_code_name_monkey_retromusic_streaming_downloads_StreamingNativeLame_encode(
        JNIEnv *env, jobject unused, jlong handle, jobject buffer, jint offset,
        jint frames, jint encoding, jbyteArray result) {
    (void)unused;
    Encoder *encoder = (Encoder *)(intptr_t)handle;
    int width = encoding == 2 ? 2 : encoding == 3 ? 1 : encoding == 21 ? 3 :
        (encoding == 4 || encoding == 22) ? 4 : 0;
    jlong capacity = (*env)->GetDirectBufferCapacity(env, buffer);
    uint8_t *pcm = (*env)->GetDirectBufferAddress(env, buffer);
    if (encoder == NULL || pcm == NULL || width == 0 || frames < 1 || frames > PCM_FRAMES ||
        offset < 0 || (jlong)offset + (jlong)frames * encoder->channels * width > capacity) {
        fail(env, "Invalid decoded PCM buffer"); return -1;
    }
    for (int i = 0; i < frames * encoder->channels; ++i)
        encoder->pcm[i] = sample(pcm + offset + i * width, encoding);
    int size = (*env)->GetArrayLength(env, result);
    jbyte *output = (*env)->GetByteArrayElements(env, result, NULL);
    if (output == NULL) return -1;
    int written = encoder->channels == 2 ?
        lame_encode_buffer_interleaved_ieee_float(encoder->lame, encoder->pcm, frames, (unsigned char *)output, size) :
        lame_encode_buffer_ieee_float(encoder->lame, encoder->pcm, encoder->pcm, frames, (unsigned char *)output, size);
    (*env)->ReleaseByteArrayElements(env, result, output, 0);
    if (written < 0) fail(env, "MP3 encoding failed");
    return written;
}

JNIEXPORT jint JNICALL
Java_code_name_monkey_retromusic_streaming_downloads_StreamingNativeLame_finish(
        JNIEnv *env, jobject unused, jlong handle, jbyteArray result) {
    (void)unused;
    Encoder *encoder = (Encoder *)(intptr_t)handle;
    if (encoder == NULL) { fail(env, "MP3 encoder is closed"); return -1; }
    int size = (*env)->GetArrayLength(env, result);
    jbyte *output = (*env)->GetByteArrayElements(env, result, NULL);
    if (output == NULL) return -1;
    int written = lame_encode_flush(encoder->lame, (unsigned char *)output, size);
    (*env)->ReleaseByteArrayElements(env, result, output, 0);
    if (written < 0) fail(env, "Cannot finish MP3 encoding");
    return written;
}

JNIEXPORT void JNICALL
Java_code_name_monkey_retromusic_streaming_downloads_StreamingNativeLame_close(
        JNIEnv *env, jobject unused, jlong handle) {
    (void)env; (void)unused;
    Encoder *encoder = (Encoder *)(intptr_t)handle;
    if (encoder != NULL) { lame_close(encoder->lame); free(encoder); }
}
