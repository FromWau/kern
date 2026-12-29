package com.fromwau.kern.logger

internal actual class Sent actual constructor(actual val writer: InstalledSink?) {
    actual var next: Int = 0
    actual var firstTaker: Int = SENT_TO_ALL
    actual var cells: IntArray? = null
    actual var row: Int = 0
    actual var waking: SinkRunner? = null
}
