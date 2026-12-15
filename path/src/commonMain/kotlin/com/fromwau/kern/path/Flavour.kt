package com.fromwau.kern.path

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.text.InternalKernApi

/** Which OS's rules a path follows: how it splits into components and the separator its joins write. */
@InternalKernApi
public enum class Flavour(public val separator: Char) {
    Posix('/'),
    Windows('\\'),
}

/** The flavour of the OS this process runs on. */
@InternalKernApi
public val hostFlavour: Flavour = if (hostOs == HostOs.Windows) Flavour.Windows else Flavour.Posix
