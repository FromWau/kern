package com.fromwau.kern.exec

/**
 * The version of the request the JVM sends kern's spawn helper, its first argument; a helper of another version
 * refuses it, so a helper left over from another kern never runs a request it would read differently.
 */
internal const val SPAWN_HELPER_PROTOCOL: Int = 1

/** The exit code of a spawn helper that refused its arguments or request, before any program ran. */
internal const val SPAWN_HELPER_REFUSED: Int = 2

/** The request's flags: the child gets a session of its own, and a working directory follows the program. */
internal const val SPAWN_NEW_SESSION: Int = 1
internal const val SPAWN_HAS_DIRECTORY: Int = 2
