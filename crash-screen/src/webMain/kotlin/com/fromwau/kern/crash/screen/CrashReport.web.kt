package com.fromwau.kern.crash.screen

// JavaScript gives a stack trace as text only.
internal actual fun Throwable.firstOwnFrame(ownPackage: String): String? = null

// Kotlin/JS keeps no package at run time.
internal actual val Throwable.typeName: String get() = this::class.simpleName ?: "Throwable"
