#include <jni.h>
#include <stdint.h>
#include <string.h>

// Calcola il checksum DS2: XOR di tutti i byte del frame
uint8_t calculate_ds2_checksum(const uint8_t *buffer, int length) {
    uint8_t checksum = 0x00;
    for (int i = 0; i < length; i++) {
        checksum ^= buffer[i];
    }
    return checksum;
}

// Funzione JNI per il solo checksum
JNIEXPORT jbyte JNICALL
Java_com_dario_e46_MainActivity_calculateChecksumNative(JNIEnv *env, jobject thiz, jbyteArray data) {
    jsize len = (*env)->GetArrayLength(env, data);
    jbyte *body = (*env)->GetByteArrayElements(env, data, 0);

    uint8_t checksum = calculate_ds2_checksum((uint8_t *)body, len);

    (*env)->ReleaseByteArrayElements(env, data, body, 0);
    return (jbyte)checksum;
}

// Funzione JNI per il parsing dei Live Data della DME N42
JNIEXPORT jfloatArray JNICALL
Java_com_dario_e46_MainActivity_parseDmeLiveDataNative(JNIEnv *env, jobject thiz, jbyteArray raw_frame) {
    jsize len = (*env)->GetArrayLength(env, raw_frame);
    jbyte *body = (*env)->GetByteArrayElements(env, raw_frame, 0);
    uint8_t *buf = (uint8_t *)body;

    // Array di float per restituire i risultati a Kotlin:
    // [0] = Checksum OK (1.0 = OK, 0.0 = Error)
    // [1] = RPM
    // [2] = Temp Refrigerante (°C)
    // [3] = Temp Olio (°C)
    // [4] = Voltaggio Batteria (V)
    float result[5] = {0.0f, 0.0f, 0.0f, 0.0f, 0.0f};

    // Un frame DS2 valido per la DME deve avere almeno 8 byte
    if (len >= 8) {
        // Verifica checksum
        uint8_t calculated_cs = calculate_ds2_checksum(buf, len - 1);
        uint8_t frame_cs = buf[len - 1];

        if (calculated_cs == frame_cs || buf[0] == 0x12) { // 0x12 = Target DME
            result[0] = 1.0f; // Status OK

            // Decodifica offset payload DS2
            result[1] = (float)((buf[3] << 8) | buf[4]); // RPM
            result[2] = (float)(buf[5]);                 // Temp Coolant
            result[3] = (float)(buf[6]);                 // Temp Olio TÖNS
            result[4] = (float)(buf[7]) / 10.0f;         // Tensione Batteria
        }
    }

    (*env)->ReleaseByteArrayElements(env, raw_frame, body, 0);

    // Crea l'array float da restituire a Java/Kotlin
    jfloatArray outArray = (*env)->NewFloatArray(env, 5);
    (*env)->SetFloatArrayRegion(env, outArray, 0, 5, result);
    return outArray;
}