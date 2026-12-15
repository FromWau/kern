#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

// env's Android read of the live environment, as bytes: libcore's Os hands each entry to NewStringUTF, which needs
// Modified UTF-8 and under CheckJNI aborts the process on anything else. Nothing here makes a Java String.

static jbyteArray bytes_of(JNIEnv *env, const char *text) {
    jsize length = (jsize) strlen(text);
    jbyteArray bytes = (*env)->NewByteArray(env, length);
    if (bytes != NULL) (*env)->SetByteArrayRegion(env, bytes, 0, length, (const jbyte *) text);
    return bytes;
}

JNIEXPORT jobjectArray JNICALL
Java_com_fromwau_kern_env_JniEnviron_environEntries(JNIEnv *env, jobject self) {
    char **entries = environ;
    jsize count = 0;
    while (entries != NULL && entries[count] != NULL) count++;
    jclass byte_array = (*env)->FindClass(env, "[B");
    if (byte_array == NULL) return NULL;
    jobjectArray result = (*env)->NewObjectArray(env, count, byte_array, NULL);
    if (result == NULL) return NULL;
    for (jsize i = 0; i < count; i++) {
        jbyteArray entry = bytes_of(env, entries[i]);
        if (entry == NULL) return NULL;
        (*env)->SetObjectArrayElement(env, result, i, entry);
        (*env)->DeleteLocalRef(env, entry);
    }
    return result;
}

// name ends in a NUL the caller appended, so it is the C string getenv takes.
JNIEXPORT jbyteArray JNICALL
Java_com_fromwau_kern_env_JniEnviron_getenvTerminated(JNIEnv *env, jobject self, jbyteArray name) {
    jbyte *terminated = (*env)->GetByteArrayElements(env, name, NULL);
    if (terminated == NULL) return NULL;
    const char *value = getenv((const char *) terminated);
    (*env)->ReleaseByteArrayElements(env, name, terminated, JNI_ABORT);
    return value == NULL ? NULL : bytes_of(env, value);
}
