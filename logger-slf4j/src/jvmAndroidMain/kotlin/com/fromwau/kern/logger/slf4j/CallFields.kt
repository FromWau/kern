package com.fromwau.kern.logger.slf4j

import org.slf4j.MDC
import org.slf4j.Marker
import org.slf4j.event.KeyValuePair

/**
 * The fields of one SLF4J call, collected when the logger copies them, on the thread that logs. So a call no sink takes
 * collects none, and a marker that throws is caught and reported as any field that throws, not thrown at the library
 * that logged.
 */
internal class CallFields(
    private val markers: List<Marker>,
    private val pairs: List<KeyValuePair> = emptyList(),
    private val hasOwnMdc: Boolean = true,
    private val threadName: () -> String? = { Thread.currentThread().name },
) : AbstractMap<String, Any?>() {
    override val entries: Set<Map.Entry<String, Any?>> by lazy(LazyThreadSafetyMode.NONE) {
        buildMap {
            if (hasOwnMdc) putAll(mdcFields())
            val names = markers.map { it.name }
            if (names.isNotEmpty()) put("marker", names.singleOrNull() ?: names)
            pairs.forEach { put(it.key, it.value) }
            // Last, so that a "thread" of the app's own wins. A virtual thread has an empty name unless given one.
            if ("thread" !in this) threadName()?.ifEmpty { null }?.let { put("thread", it) }
        }.entries
    }
}

/** Asks the adapter the `MDC` uses, which stays SLF4J's temporary one if two threads raced to use SLF4J first. */
private fun mdcFields(): Map<String, Any?> =
    (MDC.getMDCAdapter() as? KernMdcAdapter)?.fields() ?: MDC.getCopyOfContextMap().orEmpty()
