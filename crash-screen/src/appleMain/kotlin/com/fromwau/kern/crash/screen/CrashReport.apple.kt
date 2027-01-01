package com.fromwau.kern.crash.screen

// Kotlin/Native gives a stack trace as text only.
internal actual fun Throwable.firstOwnFrame(ownPackage: String): String? = null

internal actual val Throwable.typeName: String
    get() = this::class.qualifiedName ?: this::class.simpleName ?: "Throwable"
