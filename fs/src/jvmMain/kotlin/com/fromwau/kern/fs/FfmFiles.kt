package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.host.nativeUnavailable

/**
 * The C library's calls fs makes on this system.
 *
 * @property posix the calls fs shares with Kotlin/Native.
 * @property attributes the calls on extended attributes, or null on macOS, where fs copies none, as native.
 */
internal class FfmFiles private constructor(
    val posix: FfmPosixCalls,
    val attributes: LinuxAttributes?,
) {
    companion object {
        private val made: Made by lazy { make() }

        /** Why there are no calls here, or null where there are. */
        val unavailable: NativeUnavailable? get() = (made as? Made.Refused)?.why

        /** The calls, or throws [NativeUnavailableFailure] for why there are none. */
        fun calls(): FfmFiles = when (val made = made) {
            is Made.Calls -> made.calls
            is Made.Refused -> throw NativeUnavailableFailure(made.why)
        }

        /** The calls, or null where there are none. */
        fun callsOrNull(): FfmFiles? = (made as? Made.Calls)?.calls

        private fun make(): Made {
            filesUnavailable(hostOs, System.getProperty("os.arch"))?.let { return Made.Refused(it) }
            return try {
                Made.Calls(
                    when (hostOs) {
                        is HostOs.Apple -> FfmFiles(MacPosixCalls(), attributes = null)
                        else -> FfmFiles(LinuxPosixCalls(), LinuxAttributes())
                    },
                )
            } catch (_: NoSuchElementException) {
                // A symbol this C library lacks, as statx before glibc 2.28.
                Made.Refused(NativeUnavailable.OldLibc)
            } catch (_: Exception) {
                Made.Refused(NativeUnavailable.NativeAccessDenied)
            } catch (_: LinkageError) {
                Made.Refused(NativeUnavailable.NativeAccessDenied)
            }
        }
    }

    private sealed interface Made {
        class Calls(val calls: FfmFiles) : Made

        class Refused(val why: NativeUnavailable) : Made
    }
}

/**
 * Why a JVM on [os] with the CPU [osArch], as `os.arch` names it, cannot reach files through the C library, as far as
 * the system and CPU tell, or null.
 */
internal fun filesUnavailable(
    os: HostOs,
    osArch: String?,
): NativeUnavailable? = when {
    os != HostOs.Apple.MacOs -> nativeUnavailable(os, osArch)
    osArch in macArchs -> null
    else -> NativeUnavailable.UnsupportedCpu
}

/** What a JVM's `os.arch` names Apple chips and Intel Macs, which it calls `amd64` on Linux. */
private val macArchs = setOf("aarch64", "x86_64")
