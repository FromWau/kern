package com.fromwau.kern.logger.sentry

internal actual val enclosingClassesKept: Boolean = true

// Kotlin/Wasm 2.5 gives an anonymous object the simple name `<no name provided>`, which groupingName keeps.
internal actual val anonymousGroupingName: String = "<no name provided>"
