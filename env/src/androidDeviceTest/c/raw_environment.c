#include <errno.h>
#include <jni.h>
#include <stdlib.h>
#include <string.h>

// Java reaches setenv only through Os.setenv, which encodes a String, so it cannot set bytes that are not UTF-8.
static char *terminated(JNIEnv *env, jbyteArray bytes) {
    jsize length = (*env)->GetArrayLength(env, bytes);
    char *copy = malloc((size_t) length + 1);
    if (copy == NULL) return NULL;
    (*env)->GetByteArrayRegion(env, bytes, 0, length, (jbyte *) copy);
    copy[length] = '\0';
    return copy;
}

JNIEXPORT jint JNICALL
Java_com_fromwau_kern_env_RawEnvironment_setenv(JNIEnv *env, jclass type, jbyteArray name, jbyteArray value) {
    char *n = terminated(env, name);
    char *v = terminated(env, value);
    int result = n == NULL || v == NULL ? ENOMEM : setenv(n, v, 1) == 0 ? 0 : errno;
    free(n);
    free(v);
    return result;
}

JNIEXPORT jint JNICALL
Java_com_fromwau_kern_env_RawEnvironment_unsetenv(JNIEnv *env, jclass type, jbyteArray name) {
    char *n = terminated(env, name);
    int result = n == NULL ? ENOMEM : unsetenv(n) == 0 ? 0 : errno;
    free(n);
    return result;
}
