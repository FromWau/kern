package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

/** The OS this process runs on, one answer for every kern module. */
@InternalKernApi
public sealed interface HostOs {
    public data object Linux : HostOs

    public data object Windows : HostOs

    public data object Android : HostOs

    public sealed interface Apple : HostOs {
        public data object MacOs : Apple

        public data object Ios : Apple

        public data object TvOs : Apple

        public data object WatchOs : Apple
    }

    /** Any other, such as FreeBSD, a browser or a WASI host. */
    public data object Other : HostOs

    public companion object {
        /** The OS a JVM's `os.name` of [osName] names; every name is one of them, an unknown one [Other]. */
        public fun of(osName: String?): HostOs {
            val name = osName.orEmpty().lowercase()
            return when {
                // Before "win", which "darwin" holds.
                "mac" in name || "darwin" in name -> Apple.MacOs
                "win" in name -> Windows
                name == "linux" -> Linux
                else -> Other
            }
        }

        /** The OS Node's `process.platform` of [platform] names; an unknown one is [Other]. */
        public fun ofNodePlatform(platform: String): HostOs = when (platform) {
            "linux" -> Linux
            "darwin" -> Apple.MacOs
            "win32" -> Windows
            "android" -> Android
            else -> Other
        }
    }
}

/**
 * The OS this process runs on. A native build knows it from the target it was built for; the JVM reads `os.name` and
 * Node `process.platform`, once.
 */
@InternalKernApi
public expect val hostOs: HostOs
