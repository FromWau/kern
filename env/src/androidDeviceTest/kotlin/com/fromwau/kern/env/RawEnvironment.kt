package com.fromwau.kern.env

/** setenv(3) and unsetenv(3) with the exact bytes given, from the test APK's libraw_environment.so. */
internal object RawEnvironment {
    init {
        System.loadLibrary("raw_environment")
    }

    /** 0, or the errno setenv failed with. */
    @JvmStatic
    external fun setenv(
        name: ByteArray,
        value: ByteArray,
    ): Int

    /** 0, or the errno unsetenv failed with. */
    @JvmStatic
    external fun unsetenv(name: ByteArray): Int
}
