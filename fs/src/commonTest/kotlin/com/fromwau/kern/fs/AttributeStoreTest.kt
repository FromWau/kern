package com.fromwau.kern.fs

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val ACL = "system.posix_acl_access"
private const val LABEL = "security.selinux"

class AttributeStoreTest {
    @Test
    fun `a copy gets every attribute of the source and loses the ones the source lacks`() {
        val source = MemoryStore(ACL to byteArrayOf(1), "user.kern" to byteArrayOf(2))
        val copy = MemoryStore("system.posix_acl_default" to byteArrayOf(3))

        assertTrue(copyAttributes(source, copy))

        assertEquals(mapOf(ACL to listOf<Byte>(1), "user.kern" to listOf<Byte>(2)), copy.contents())
    }

    @Test
    fun `a value the copy already holds is not set again`() {
        val source = MemoryStore(LABEL to byteArrayOf(1))
        val copy = MemoryStore(LABEL to byteArrayOf(1), refusesSet = true)

        assertTrue(copyAttributes(source, copy))
    }

    @Test
    fun `a value the copy will not take fails the copy`() {
        val source = MemoryStore(LABEL to byteArrayOf(1))
        val copy = MemoryStore(LABEL to byteArrayOf(2), refusesSet = true)

        assertFalse(copyAttributes(source, copy))
    }

    @Test
    fun `a source whose names cannot be read fails the copy`() {
        assertFalse(copyAttributes(MemoryStore(unreadable = true), MemoryStore()))
    }

    @Test
    fun `a file whose attributes cannot be read counts as carrying some`() {
        assertTrue(MemoryStore(unreadable = true).carriesAttributes())
    }

    @Test
    fun `a security label alone is not counted as an attribute the file carries`() {
        assertFalse(MemoryStore(LABEL to byteArrayOf(1)).carriesAttributes())
        assertFalse(listOf(LABEL).holdsMoreThanSecurityLabels())
    }

    @Test
    fun `any other attribute beside a security label is counted`() {
        assertTrue(MemoryStore(LABEL to byteArrayOf(1), ACL to byteArrayOf(2)).carriesAttributes())
        assertTrue(listOf(LABEL, "user.kern").holdsMoreThanSecurityLabels())
    }
}

/** Attributes kept in memory; [unreadable] fails every read, and [refusesSet] every set. */
private class MemoryStore(
    vararg attributes: Pair<String, ByteArray>,
    private val unreadable: Boolean = false,
    private val refusesSet: Boolean = false,
) : AttributeStore {
    private val values = attributes.toMap().toMutableMap()

    fun contents(): Map<String, List<Byte>> = values.mapValues { it.value.toList() }

    override fun names(): List<String>? = if (unreadable) null else values.keys.toList()

    override fun value(name: String): ByteArray? = if (unreadable) null else values[name]

    override fun set(
        name: String,
        value: ByteArray,
    ): Boolean {
        if (refusesSet) return false
        values[name] = value
        return true
    }

    override fun remove(name: String): Boolean = values.remove(name) != null
}
