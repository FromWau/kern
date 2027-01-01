package com.fromwau.kern.crash.screen

internal actual fun Throwable.firstOwnFrame(ownPackage: String): String? =
    stackTrace.firstOrNull { it.isOwn(ownPackage) }?.toString()

// A local class and an anonymous object have no qualified name.
internal actual val Throwable.typeName: String get() = this::class.qualifiedName ?: javaClass.name

private fun StackTraceElement.isOwn(ownPackage: String): Boolean =
    className.startsWith("$ownPackage.") || NOT_OWN.none { className.startsWith(it) }

/** Where the frames are of the platform or of the libraries every app with a crash screen has. */
private val NOT_OWN = listOf(
    "com.fromwau.kortex.",
    "com.fromwau.kern.",
    "com.fromwau.klap.",
    "java.",
    "javax.",
    "jdk.",
    "sun.",
    "com.sun.",
    "android.",
    "com.android.",
    "dalvik.",
    "libcore.",
    "kotlin.",
    "kotlinx.",
    "androidx.",
    "org.jetbrains.compose.",
    "org.jetbrains.skia.",
    "org.jetbrains.skiko.",
)
