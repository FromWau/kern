package com.fromwau.kern.fs

import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.hostFlavour

internal actual val systemTakesDotDotByName: Boolean = hostFlavour == Flavour.Windows

internal actual val linkAboveRootRefused: Boolean = hostFlavour == Flavour.Windows
