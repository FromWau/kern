package com.fromwau.kern.host

/**
 * Why kern cannot reach what it needs from the system in this runtime, such as its C library or its time zone database;
 * each answer says what would fix it.
 */
public enum class NativeUnavailable {
    /** The JVM runs on a system other than Linux, where kern calls no C library from the JVM. Run it on Linux. */
    NotLinux,

    /**
     * The JVM, or Node.js for a file lock, runs on a CPU other than x86_64 or aarch64, whose constants and layouts kern
     * does not hold. Run on an x86_64 or aarch64 machine.
     */
    UnsupportedCpu,

    /**
     * The JVM denies kern native access. Run it with `--enable-native-access=ALL-UNNAMED`, or put
     * `Enable-Native-Access: ALL-UNNAMED` in an executable jar's manifest.
     */
    NativeAccessDenied,

    /** The C library lacks a call kern needs, as glibc before 2.28 lacks `statx`: kern needs glibc 2.28 or newer. */
    OldLibc,

    /** A browser page has no file system. Run the code on Node.js, which kern reaches files through. */
    Browser,

    /**
     * A WASI host cannot do what was asked. Either it pre-opened no folder, so no path can be reached: pass one, such
     * as wasmtime's `--dir` or the `preopens` of Node's `WASI`. Or WASI preview1 has no such call, as for a file lock:
     * build the code for JS or wasmJs and run it on Node.js instead.
     */
    Wasi,

    /**
     * Node.js has no `node:ffi` module, so kern cannot call the C library's file lock: Node 26.1 to 26.8 need
     * `--experimental-ffi`, Node 26.9 and newer have it unless started with `--no-experimental-ffi`, and older Node and
     * Bun have none. Run Node 26.9 or newer.
     */
    NodeWithoutFfi,

    /** Node.js runs with `--permission` and refuses `node:ffi`. Start it with `--allow-ffi` too. */
    FfiDenied,

    /**
     * Node.js runs on Windows, where kern's file lock is `LockFileEx` on a handle, and Node's file descriptors give no
     * handle to lock. Run Node on Linux or macOS, or use kern's JVM or native targets on Windows.
     */
    NodeOnWindows,

    /**
     * Node.js runs on a system other than Linux, macOS and Windows, such as Android (Termux) or FreeBSD, where kern
     * calls no C library through `node:ffi`. Run Node on Linux or macOS.
     */
    NodeOnOtherSystem,

    /**
     * WASI has no time zone database kern can read: kern reads no TZif files on WASI, and WASI has no `Intl`. Build the
     * code for JS or wasmJs, whose `Intl` holds the database, or name the zone by its offset, such as `+02:00`, or as
     * `UTC`.
     */
    WasiWithoutTimeZones,

    /**
     * This JavaScript runtime has no `Intl` that answers a zone's offset, as a Node.js built without ICU
     * (`--with-intl=none`) has none. Run an official Node.js build, which has full ICU, or a current browser.
     */
    NoIntlOffsets,

    /**
     * This Windows has no `icu.dll` that answers a zone's offsets; Windows 10 version 1903 and newer carry one. Update
     * Windows, or name the zone by its offset, such as `+02:00`, or as `UTC`.
     */
    NoWindowsIcu,
}
