#include <jni.h>
#include <stdint.h>

// Calcola il checksum DS2: XOR di tutti i byte del frame
uint8_t calculate_ds2_checksum(const uint8_t *buffer, int length) {
    uint8_t checksum = 0x00;
    for (int i = 0; i < length; i++) {
        checksum ^= buffer[i];
    }
    return checksum;
}

// Funzione JNI esposta a Kotlin
JNIEXPORT jbyte JNICALL
Java_com_dario_e46_MainActivity_calculateChecksumNative(JNIEnv *env, jobject thiz, jbyteArray data) {
    jsize len = (*env)->GetArrayLength(env, data);
    jbyte *body = (*env)->GetByteArrayElements(env, data, 0);

    uint8_t checksum = calculate_ds2_checksum((uint8_t *)body, len);

    (*env)->ReleaseByteArrayElements(env, data, body, 0);
    return (jbyte)checksum;
}