package com.fromwau.kern.fs.coroutines

// ART's own threads open and close descriptors while a test runs, as the JVM's do.
internal actual val runtimeOpensDescriptors: Boolean = true
