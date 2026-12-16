package com.fromwau.kern.socket

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.InternalKernApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

// The one socket test CI runs on the JVM off Linux.
@OptIn(InternalKernApi::class)
class LinuxOnlyJvmTest {
    @Test
    fun `a pair is made on Linux and answers Unsupported NotLinux on any other system`() {
        val pair = UnixSocket.pair()

        if (hostOs == HostOs.Linux) {
            val (one, other) = assertIs<Result.Success<Pair<UnixSocket, UnixSocket>>>(pair, "$pair").value
            one.close()
            other.close()
        } else {
            assertEquals(Err(SocketError.Unsupported(NativeUnavailable.NotLinux)), pair)
        }
    }
}
