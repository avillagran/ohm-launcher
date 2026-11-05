#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "t3_protocol.h"

/* JNI shim over the lib-t3-rust C ABI (see include/t3_protocol.h).
 * Transport payloads are arbitrary UTF-8 JSON, so every exchange uses JNI byte
 * arrays; JNI's modified-UTF-8 string helpers are never used for the wire.
 * All Rust results are copied into a jbyteArray before t3_string_free runs,
 * and the only heap allocation here is the outgoing command copy. */

JNIEXPORT jlong JNICALL Java_cl_villagranquiroz_ohm_1launcher_T3ProtocolClient_create(
        JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jlong)(uintptr_t)t3_client_new();
}

/* Raw call: returns the Rust-owned response pointer as a jlong. The caller
 * MUST pair it with freeString; use call() below unless you need the raw
 * pointer. */
JNIEXPORT jlong JNICALL Java_cl_villagranquiroz_ohm_1launcher_T3ProtocolClient_rawCall(
        JNIEnv *env, jclass clazz, jlong handle, jbyteArray input) {
    (void)clazz;
    if (input == NULL) return 0;
    jsize len = (*env)->GetArrayLength(env, input);
    if (len <= 0) return 0;
    uint8_t *copy = (uint8_t *)malloc((size_t)len);
    if (copy == NULL) {
        jclass ex = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
        if (ex != NULL) (*env)->ThrowNew(env, ex, "t3jni command copy");
        return 0;
    }
    (*env)->GetByteArrayRegion(env, input, 0, len, (jbyte *)copy);
    if ((*env)->ExceptionCheck(env)) {
        free(copy);
        return 0;
    }
    char *response = t3_client_call((void *)(uintptr_t)handle, copy, (size_t)len);
    free(copy);
    return (jlong)(uintptr_t)response;
}

JNIEXPORT jbyteArray JNICALL Java_cl_villagranquiroz_ohm_1launcher_T3ProtocolClient_call(
        JNIEnv *env, jclass clazz, jlong handle, jbyteArray input) {
    jlong raw = Java_cl_villagranquiroz_ohm_1launcher_T3ProtocolClient_rawCall(env, clazz,
            handle, input);
    if (raw == 0) return NULL;
    char *response = (char *)(uintptr_t)raw;
    /* The Rust side always returns a JSON document with no embedded NULs;
     * strlen is bounded by the 8 MiB input cap plus the small result frame. */
    size_t len = strlen(response);
    jbyteArray out = (*env)->NewByteArray(env, (jsize)len);
    if (out != NULL) {
        (*env)->SetByteArrayRegion(env, out, 0, (jsize)len, (const jbyte *)response);
    }
    t3_string_free(response);
    return out;
}

JNIEXPORT void JNICALL Java_cl_villagranquiroz_ohm_1launcher_T3ProtocolClient_freeString(
        JNIEnv *env, jclass clazz, jlong pointer) {
    (void)env;
    (void)clazz;
    t3_string_free((char *)(uintptr_t)pointer);
}

JNIEXPORT void JNICALL Java_cl_villagranquiroz_ohm_1launcher_T3ProtocolClient_destroy(
        JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    t3_client_free((void *)(uintptr_t)handle);
}
