package com.fromwau.kern.exec

// The JVM side of what kern's spawn helper and the JVM agree on; spawn_helper.c and kern_exec_child.h hold the C side.

/**
 * The version of the request the JVM sends kern's spawn helper, its first argument; a helper of another version
 * refuses it, so a helper left over from another kern never runs a request it would read differently.
 */
internal const val SPAWN_HELPER_PROTOCOL: Int = 2

/**
 * The exit code of a spawn helper that refused its arguments or request before any program ran, and the first byte of
 * the refusal it sends on the socket.
 */
internal const val SPAWN_HELPER_REFUSED: Int = 2

/** The flags that open the request, by their bits. */
internal enum class SpawnRequestFlag(val bit: Int) {
    /** The child gets a session of its own. */
    NewSession(1),

    /** A working directory follows the program. */
    HasDirectory(2),
}

/** The descriptor the helper finds its socket at, its second argument. */
internal const val HELPER_SOCKET: Int = 3

/** The largest message of the start the JVM sends, at most what the helper reads at once. */
internal const val HELPER_MESSAGE_BYTES: Int = 65_536

/** The room for the helper's largest message, its refusal. */
internal const val HELPER_REFUSAL_BYTES: Long = 512L
