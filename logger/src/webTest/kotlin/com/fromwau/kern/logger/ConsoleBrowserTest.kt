package com.fromwau.kern.logger

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

@JsName("console")
private external object DevTools {
    var debug: (String) -> Unit
    var info: (String) -> Unit
    var warn: (String) -> Unit
    var error: (String) -> Unit
}

class ConsoleBrowserTest {
    @Test
    fun `each level goes to the console method the devtools filter by`() {
        val printed = mutableListOf<String>()
        val before = listOf(DevTools.debug, DevTools.info, DevTools.warn, DevTools.error)
        val logger = testLogger()
        val _ = logger.addOrFail(PlatformSink())
        val log = logger.tag("app")
        DevTools.debug = { printed += "debug: ${it.substringAfterLast(" - ")}" }
        DevTools.info = { printed += "info: ${it.substringAfterLast(" - ")}" }
        DevTools.warn = { printed += "warn: ${it.substringAfterLast(" - ")}" }
        DevTools.error = { printed += "error: ${it.substringAfterLast(" - ")}" }
        try {
            log.d { "d" }
            log.i { "i" }
            log.w { "w" }
            log.e { "e" }
            val _ = logger.flush(1.seconds)
        } finally {
            DevTools.debug = before[0]
            DevTools.info = before[1]
            DevTools.warn = before[2]
            DevTools.error = before[3]
            logger.removeAll()
        }

        assertEquals(listOf("debug: d", "info: i", "warn: w", "error: e"), printed)
    }
}
