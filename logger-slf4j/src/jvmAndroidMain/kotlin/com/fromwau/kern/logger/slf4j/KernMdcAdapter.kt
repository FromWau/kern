package com.fromwau.kern.logger.slf4j

import java.util.Deque
import java.util.LinkedList
import org.slf4j.spi.MDCAdapter

/**
 * The `MDC` of each thread. A new thread starts with an empty one: were it to inherit, a pool's thread would keep the
 * values of the request that happened to start it.
 */
internal class KernMdcAdapter : MDCAdapter {
    // The maps and lists are replaced and never changed.
    private val values = ThreadLocal<Map<String, String?>>()
    private val stacks = ThreadLocal<Map<String, List<String?>>>()

    /** The values of this thread, those pushed by key as a list with the last pushed first. */
    fun fields(): Map<String, Any?> = stacks.get().orEmpty() + values.get().orEmpty()

    override fun put(key: String, value: String?) = values.replaceWith(values.get().orEmpty() + (key to value))

    override fun get(key: String): String? = values.get()?.get(key)

    override fun remove(key: String) = values.replaceWith(values.get().orEmpty() - key)

    override fun clear() {
        values.remove()
        stacks.remove()
    }

    override fun getCopyOfContextMap(): Map<String, String?>? = values.get()?.let { HashMap(it) }

    override fun setContextMap(contextMap: Map<String, String?>?) = values.replaceWith(contextMap.orEmpty().toMap())

    override fun pushByKey(key: String?, value: String?) {
        if (key != null) stacks.replaceWith(stacks.get().orEmpty() + (key to listOf(value) + stackOf(key)))
    }

    override fun popByKey(key: String?): String? {
        val stack = stackOf(key)
        if (key == null || stack.isEmpty()) return null
        val rest = stack.drop(1)
        val others = stacks.get().orEmpty() - key
        stacks.replaceWith(if (rest.isEmpty()) others else others + (key to rest))
        return stack.first()
    }

    // An ArrayDeque refuses null, which MDC.pushByKey takes.
    override fun getCopyOfDequeByKey(key: String?): Deque<String?>? =
        stackOf(key).takeIf { it.isNotEmpty() }?.let { LinkedList(it) }

    override fun clearDequeByKey(key: String?) {
        if (key != null) stacks.replaceWith(stacks.get().orEmpty() - key)
    }

    private fun stackOf(key: String?): List<String?> = stacks.get()?.get(key).orEmpty()
}

/**
 * Removes the value for an empty map, so a pool's thread keeps nothing of Kotlin's: a class of the app left in a
 * thread local keeps the whole app in memory after a server unloads it.
 */
private fun <V> ThreadLocal<Map<String, V>>.replaceWith(map: Map<String, V>) = if (map.isEmpty()) remove() else set(map)
