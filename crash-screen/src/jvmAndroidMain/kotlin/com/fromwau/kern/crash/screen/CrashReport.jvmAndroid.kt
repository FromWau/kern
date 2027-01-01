package com.fromwau.kern.crash.screen

internal actual fun Throwable.firstOwnFrame(ownPackage: String): String? =
    // A limit, as causes can go round in a circle.
    generateSequence(this) { thrown -> readOr({ null }) { thrown.cause } }
        .take(MAX_THROWABLES)
        .firstNotNullOfOrNull { thrown ->
            readOr({ null }) { thrown.stackTrace.firstOrNull { it.isOwn(ownPackage) }?.toString() }
        }

private const val MAX_THROWABLES = 20

// A local class and an anonymous object have no qualified name.
internal actual val Throwable.typeName: String get() = this::class.qualifiedName ?: javaClass.name

private fun StackTraceElement.isOwn(ownPackage: String): Boolean =
    className.startsWith("$ownPackage.") || NOT_OWN.none { className.startsWith(it) }

/** Packages of the platform, Kotlin and Compose, and of kern, klap and kortex, which are passed over alike. */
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
