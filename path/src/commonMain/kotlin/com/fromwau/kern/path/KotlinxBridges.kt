package com.fromwau.kern.path

import kotlinx.io.files.Path as KotlinxPath

/** This path as kotlinx-io's Path; null when it is not valid Unicode, the one way it fails. */
public fun Path.toKotlinxPathOrNull(): KotlinxPath? = toStringOrNull()?.let(::KotlinxPath)

/** The kern path this kotlinx-io path spells, read under the host's rules. */
public fun KotlinxPath.toKernPath(): Path = Path(toString())
