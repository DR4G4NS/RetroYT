#include <jni.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "layer3.h"

typedef struct {
    shine_t shine;
    int channels;
    int frames;
    int finished;
    int16_t pcm[SHINE_MAX_SAMPLES * 2];
} Encoder;

static void fail(JNIEnv *env, const char *message) {
    jclass error = (*env)->FindClass(env, "java/io/IOException");
    if (error != NULL) (*env)->ThrowNew(env, error, message);
}

JNIEXPORT jlong JNICALL
Java_code_name_monkey_retromusic_streaming_downloads_StreamingNativeShine_open(
        JNIEnv *env, jobject unused, jint rate, jint channels, jint bitrate) {
    (void)unused;
    if (channels < 1 || channels > 2 ||
        !(bitrate == 64 || bitrate == 96 || bitrate == 128 || bitrate == 192 || bitrate == 256 || bitrate == 320)) {
        fail(env, "Invalid MP3 encoder configuration");
        return 0;
    }
    /* Unsupported rates/bitrates return before any samples or bytes are
     * consumed; the caller can use LAME's higher-fidelity resampling. */
    if (shine_check_config(rate, bitrate) < 0) return 0;
    /* Upstream does not publish resvDrain ancillary bits when a single
     * granule/channel exceeds its 12-bit part2_3_length. Keep those legal
     * high-bitrate mono configurations on LAME instead of corrupting MP3. */
    int frame_samples = rate >= 32000 ? 1152 : 576;
    int granules = frame_samples / 576;
    int max_frame_bytes = (frame_samples * bitrate * 1000 + rate * 8 - 1) / (rate * 8);
    int side_info_bits = 8 * (4 + (granules == 2 ? (channels == 1 ? 17 : 32) : (channels == 1 ? 9 : 17)));
    if ((max_frame_bytes * 8 - side_info_bits + granules * channels - 1) / (granules * channels) > 4095)
        return 0;
    Encoder *encoder = calloc(1, sizeof(*encoder));
    if (encoder == NULL) { fail(env, "Cannot allocate MP3 encoder"); return 0; }
    shine_config_t config = {0};
    shine_set_config_mpeg_defaults(&config.mpeg);
    config.wave.samplerate = rate;
    config.wave.channels = channels;
    config.mpeg.bitr = bitrate;
    config.mpeg.mode = channels == 1 ? MONO : STEREO;
    encoder->shine = shine_initialise(&config);
    if (encoder->shine == NULL) {
        free(encoder); fail(env, "Cannot initialize MP3 encoder"); return 0;
    }
    encoder->channels = channels;
    encoder->frames = shine_samples_per_pass(encoder->shine);
    if (encoder->frames < 1 || encoder->frames > SHINE_MAX_SAMPLES) {
        shine_close(encoder->shine); free(encoder);
        fail(env, "Invalid MP3 frame size"); return 0;
    }
    return (jlong)(intptr_t)encoder;
}

JNIEXPORT jint JNICALL
Java_code_name_monkey_retromusic_streaming_downloads_StreamingNativeShine_frames(
        JNIEnv *env, jobject unused, jlong handle) {
    (void)unused;
    Encoder *encoder = (Encoder *)(intptr_t)handle;
    if (encoder == NULL || encoder->finished) { fail(env, "MP3 encoder is closed"); return 0; }
    return encoder->frames;
}

static int copy_result_at(JNIEnv *env, jbyteArray output, unsigned char *data, int written, int offset) {
    if (written < 0 || (written > 0 && data == NULL) ||
        written > (*env)->GetArrayLength(env, output) - offset) {
        fail(env, "MP3 encoding failed"); return -1;
    }
    if (written > 0) (*env)->SetByteArrayRegion(env, output, offset, written, (jbyte *)data);
    return (*env)->ExceptionCheck(env) ? -1 : written;
}

/* The MediaCodec buffer is little endian on every Android ABI. memcpy permits
 * unaligned buffers without aliasing UB. Non-finite float samples become silence. */
static int16_t sample(const uint8_t *pcm, int encoding) {
    if (encoding == 2) { int16_t value; memcpy(&value, pcm, 2); return value; }
    if (encoding == 3) return ((int)pcm[0] - 128) * 256;
    if (encoding == 21) {
        uint16_t value = (uint16_t)pcm[1] | ((uint16_t)pcm[2] << 8);
        int16_t signed_value; memcpy(&signed_value, &value, 2); return signed_value;
    }
    if (encoding == 22) { int16_t value; memcpy(&value, pcm + 2, 2); return value; }
    float value; memcpy(&value, pcm, 4);
    if (!isfinite(value)) return 0;
    if (value <= -1.0f) return INT16_MIN;
    if (value >= 1.0f) return INT16_MAX;
    long quantized = lrintf(value * 32768.0f);
    return (int16_t)(quantized > INT16_MAX ? INT16_MAX : quantized);
}

JNIEXPORT jint JNICALL
Java_code_name_monkey_retromusic_streaming_downloads_StreamingNativeShine_encode(
        JNIEnv *env, jobject unused, jlong handle, jobject buffer,
        jint offset, jint encoding, jbyteArray output) {
    (void)unused;
    Encoder *encoder = (Encoder *)(intptr_t)handle;
    int width = encoding == 2 ? 2 : encoding == 3 ? 1 : encoding == 21 ? 3 :
        (encoding == 4 || encoding == 22) ? 4 : 0;
    uint8_t *pcm = (*env)->GetDirectBufferAddress(env, buffer);
    jlong capacity = (*env)->GetDirectBufferCapacity(env, buffer);
    if (encoder == NULL || encoder->finished || pcm == NULL || width == 0 || offset < 0 ||
        (jlong)offset + (jlong)encoder->frames * encoder->channels * width > capacity) {
        fail(env, "Invalid decoded PCM buffer"); return -1;
    }
    for (int i = 0; i < encoder->frames * encoder->channels; ++i)
        encoder->pcm[i] = sample(pcm + offset + i * width, encoding);
    int written = 0;
    unsigned char *data = shine_encode_buffer_interleaved(encoder->shine, encoder->pcm, &written);
    return copy_result_at(env, output, data, written, 0);
}

JNIEXPORT jint JNICALL
Java_code_name_monkey_retromusic_streaming_downloads_StreamingNativeShine_finish(
        JNIEnv *env, jobject unused, jlong handle, jbyteArray output) {
    (void)unused;
    Encoder *encoder = (Encoder *)(intptr_t)handle;
    if (encoder == NULL || encoder->finished) { fail(env, "MP3 encoder is closed"); return -1; }
    int total = 0;
    int written = 0;
    /* The polyphase/MDCT analysis has delayed samples. Two bounded zero passes
     * drain that history even for MPEG-II's shorter 576-sample frame. Merely
     * flushing bits would otherwise discard an audible tail on exact blocks. */
    memset(encoder->pcm, 0, sizeof(encoder->pcm));
    for (int pass = 0; pass < 2; ++pass) {
        unsigned char *data = shine_encode_buffer_interleaved(encoder->shine, encoder->pcm, &written);
        if (copy_result_at(env, output, data, written, total) < 0) return -1;
        total += written;
    }
    unsigned char *data = shine_flush(encoder->shine, &written);
    encoder->finished = 1;
    if (copy_result_at(env, output, data, written, total) < 0) return -1;
    return total + written;
}

JNIEXPORT void JNICALL
Java_code_name_monkey_retromusic_streaming_downloads_StreamingNativeShine_close(
        JNIEnv *env, jobject unused, jlong handle) {
    (void)env; (void)unused;
    Encoder *encoder = (Encoder *)(intptr_t)handle;
    if (encoder != NULL) { shine_close(encoder->shine); free(encoder); }
}
