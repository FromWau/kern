package com.fromwau.kern.logger

import kotlin.jvm.JvmField

internal actual class Sent actual constructor(actual val writer: InstalledSink?) {
    @JvmField
    actual var next: Int = 0

    @JvmField
    actual var firstTaker: Int = SENT_TO_ALL

    @JvmField
    actual var cells: IntArray? = null

    @JvmField
    actual var row: Int = 0

    @JvmField
    actual var waking: SinkRunner? = null
}
