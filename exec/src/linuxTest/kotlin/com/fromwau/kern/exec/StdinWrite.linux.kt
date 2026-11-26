package com.fromwau.kern.exec

actual fun <T> withStdinWrittenBy(
    write: (ByteArray) -> String?,
    block: () -> T,
): T {
    testStdinWrite = write
    try {
        return block()
    } finally {
        testStdinWrite = null
    }
}
