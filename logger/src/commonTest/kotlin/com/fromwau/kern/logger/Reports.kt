package com.fromwau.kern.logger

import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update

/** What a logger under test reported. Sinks report on their own workers while a test reads, so a read sees a copy. */
internal class Reports : AbstractMutableList<String>() {
    private val lines = atomic(emptyList<String>())

    override val size: Int
        get() = lines.value.size

    override fun get(index: Int): String = lines.value[index]

    override fun iterator(): MutableIterator<String> = lines.value.toMutableList().iterator()

    override fun add(index: Int, element: String) =
        lines.update { it.toMutableList().apply { add(index, element) } }

    override fun add(element: String): Boolean {
        lines.update { it + element }
        return true
    }

    override fun set(index: Int, element: String): String {
        val before = get(index)
        lines.update { it.toMutableList().apply { set(index, element) } }
        return before
    }

    override fun removeAt(index: Int): String {
        val before = get(index)
        lines.update { it.toMutableList().apply { val _ = removeAt(index) } }
        return before
    }

    override fun clear() {
        lines.value = emptyList()
    }
}
