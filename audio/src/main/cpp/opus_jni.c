#include <jni.h>
#include <stdint.h>
#include <opus.h>

#define MAX_FRAME 960
#define MAX_PACKET 1000
#define JNAME(name) Java_app_roadlink_audio_OpusNative_##name

static jlong to_handle(void *p) { return (jlong)(intptr_t)p; }
#define ENC(h) ((OpusEncoder *)(intptr_t)(h))
#define DEC(h) ((OpusDecoder *)(intptr_t)(h))

JNIEXPORT jstring JNICALL JNAME(version)(JNIEnv *env, jobject self) {
    return (*env)->NewStringUTF(env, opus_get_version_string());
}

JNIEXPORT jlong JNICALL JNAME(encoderCreate)(JNIEnv *env, jobject self, jint rate, jint complexity) {
    int error;
    OpusEncoder *e = opus_encoder_create(rate, 1, OPUS_APPLICATION_VOIP, &error);
    if (error != OPUS_OK) return 0;
    opus_encoder_ctl(e, OPUS_SET_SIGNAL(OPUS_SIGNAL_VOICE));
    opus_encoder_ctl(e, OPUS_SET_COMPLEXITY(complexity));
    opus_encoder_ctl(e, OPUS_SET_INBAND_FEC(1));
    opus_encoder_ctl(e, OPUS_SET_VBR(1));
    opus_encoder_ctl(e, OPUS_SET_VBR_CONSTRAINT(1));
    return to_handle(e);
}

JNIEXPORT void JNICALL JNAME(encoderConfigure)(JNIEnv *env, jobject self, jlong h, jint bitrate, jint loss) {
    opus_encoder_ctl(ENC(h), OPUS_SET_BITRATE(bitrate));
    opus_encoder_ctl(ENC(h), OPUS_SET_PACKET_LOSS_PERC(loss));
}

JNIEXPORT void JNICALL JNAME(encoderReset)(JNIEnv *env, jobject self, jlong h) {
    opus_encoder_ctl(ENC(h), OPUS_RESET_STATE);
}

/* Returns the packet size, or a negative Opus error. */
JNIEXPORT jint JNICALL JNAME(encode)(JNIEnv *env, jobject self, jlong h, jshortArray pcm, jint samples, jbyteArray out) {
    opus_int16 in[MAX_FRAME];
    unsigned char packet[MAX_PACKET];
    jsize capacity = (*env)->GetArrayLength(env, out);
    if (samples > MAX_FRAME || samples > (*env)->GetArrayLength(env, pcm)) return OPUS_BAD_ARG;
    (*env)->GetShortArrayRegion(env, pcm, 0, samples, in);
    int n = opus_encode(ENC(h), in, samples, packet, capacity < MAX_PACKET ? capacity : MAX_PACKET);
    if (n > 0) (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte *)packet);
    return n;
}

JNIEXPORT void JNICALL JNAME(encoderDestroy)(JNIEnv *env, jobject self, jlong h) { opus_encoder_destroy(ENC(h)); }

JNIEXPORT jlong JNICALL JNAME(decoderCreate)(JNIEnv *env, jobject self, jint rate) {
    int error;
    OpusDecoder *d = opus_decoder_create(rate, 1, &error);
    return error == OPUS_OK ? to_handle(d) : 0;
}

JNIEXPORT void JNICALL JNAME(decoderReset)(JNIEnv *env, jobject self, jlong h) {
    opus_decoder_ctl(DEC(h), OPUS_RESET_STATE);
}

/* packet == null conceals a lost frame; fec != 0 recovers the frame before this packet. */
JNIEXPORT jint JNICALL JNAME(decode)(JNIEnv *env, jobject self, jlong h, jbyteArray packet, jint fec, jshortArray pcm, jint samples) {
    opus_int16 out[MAX_FRAME];
    unsigned char in[MAX_PACKET];
    jsize size = 0;
    if (samples > MAX_FRAME || samples > (*env)->GetArrayLength(env, pcm)) return OPUS_BAD_ARG;
    if (packet != NULL) {
        size = (*env)->GetArrayLength(env, packet);
        if (size > MAX_PACKET) return OPUS_INVALID_PACKET;
        (*env)->GetByteArrayRegion(env, packet, 0, size, (jbyte *)in);
    }
    int n = opus_decode(DEC(h), packet != NULL ? in : NULL, size, out, samples, fec);
    if (n > 0) (*env)->SetShortArrayRegion(env, pcm, 0, n, out);
    return n;
}

JNIEXPORT void JNICALL JNAME(decoderDestroy)(JNIEnv *env, jobject self, jlong h) { opus_decoder_destroy(DEC(h)); }
