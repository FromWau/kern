package com.fromwau.kern.host

/** Why kern cannot call the system's C library from this runtime; each answer says what would fix it. */
public enum class NativeUnavailable {
    /** The JVM runs on a system other than Linux, and kern calls Linux's libc from the JVM. */
    NotLinux,

    /** The JVM runs on a CPU other than x86_64 or aarch64, whose constants and layouts kern does not hold. */
    UnsupportedCpu,

    /**
     * The JVM denies kern native access. Run it with `--enable-native-access=ALL-UNNAMED`, or put
     * `Enable-Native-Access: ALL-UNNAMED` in an executable jar's manifest.
     */
    NativeAccessDenied,

    /** The C library lacks a call kern needs, as glibc before 2.28 lacks `statx`: kern needs glibc 2.28 or newer. */
    OldLibc,
}
