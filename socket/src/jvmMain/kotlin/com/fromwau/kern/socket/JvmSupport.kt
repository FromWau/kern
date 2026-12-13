@file:OptIn(InternalKernApi::class)

package com.fromwau.kern.socket

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.nativeAccessRefused
import com.fromwau.kern.host.nativeUnavailableHere
import com.fromwau.kern.text.InternalKernApi

// Worked out on the first use.
internal actual val unableToReach: NativeUnavailable? by lazy {
    when (val here = nativeUnavailableHere) {
        NativeUnavailable.NotLinux, NativeUnavailable.UnsupportedCpu -> here
        // The system and CPU check never answers these: native access is tried below, sockets need no statx, and the
        // rest are the web's.
        NativeUnavailable.NativeAccessDenied,
        NativeUnavailable.OldLibc,
        NativeUnavailable.Browser,
        NativeUnavailable.Wasi,
        NativeUnavailable.NodeWithoutFfi,
        NativeUnavailable.FfiDenied,
        NativeUnavailable.NodeOnWindows,
        NativeUnavailable.NodeOnOtherSystem,
        NativeUnavailable.WasiWithoutTimeZones,
        NativeUnavailable.NoIntlOffsets,
        NativeUnavailable.NoWindowsIcu,
        null,
        ->
            NativeUnavailable.NativeAccessDenied.takeIf { nativeAccessRefused { LibC.close(-1) } }
    }
}
