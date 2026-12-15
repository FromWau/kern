package com.fromwau.kern.env

/**
 * The process's live environment as C holds it, in bytes: every entry of `environ`, and a value by name as `getenv`
 * reads it. Android has no Java API for these bytes, since libcore's `Os` decodes each entry through JNI's
 * `NewStringUTF`. Through JNI only because ART has no `java.lang.foreign` (FFM); with FFM this would be one more
 * implementation, and nothing else would change.
 */
internal interface NativeEnviron {
    /** Each `NAME=value` entry of `environ`, as its bytes. */
    fun entries(): List<ByteArray>

    /** The value `getenv` holds for [name], a name holding no NUL, or null when it is not set. */
    fun getenv(name: ByteArray): ByteArray?
}

/** [NativeEnviron] through `libkern_env.so`, which env's AAR holds for every ABI kern ships. */
internal class JniEnviron private constructor() : NativeEnviron {
    override fun entries(): List<ByteArray> = environEntries().asList()

    override fun getenv(name: ByteArray): ByteArray? = getenvTerminated(name + 0.toByte())

    private external fun environEntries(): Array<ByteArray>

    private external fun getenvTerminated(name: ByteArray): ByteArray?

    companion object {
        /** One, once its library is loaded; null when the app holds none for this device's ABI. */
        fun loadedOrNull(): JniEnviron? = try {
            System.loadLibrary("kern_env")
            JniEnviron()
        } catch (_: UnsatisfiedLinkError) {
            null
        }
    }
}
