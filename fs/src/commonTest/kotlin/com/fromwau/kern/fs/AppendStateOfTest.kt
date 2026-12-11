package com.fromwau.kern.fs

import kotlin.test.Test
import kotlin.test.assertEquals

class AppendStateOfTest {
    private val opened = FileKey(device = 1, inode = 1)
    private val other = FileKey(device = 1, inode = 2)

    @Test
    fun `a file with no name left is Deleted even where the path names it`() {
        assertEquals(AppendState.Deleted, appendStateOf(deleted = true, keyAtPath = opened, opened))
        assertEquals(AppendState.Deleted, appendStateOf(deleted = true, keyAtPath = null, opened))
    }

    @Test
    fun `a path naming the open file is Same whether or not the link count is known`() {
        assertEquals(AppendState.Same, appendStateOf(deleted = false, keyAtPath = opened, opened))
        assertEquals(AppendState.Same, appendStateOf(deleted = null, keyAtPath = opened, opened))
    }

    @Test
    fun `a path naming another file or nothing is Moved while the file keeps a name`() {
        assertEquals(AppendState.Moved, appendStateOf(deleted = false, keyAtPath = other, opened))
        assertEquals(AppendState.Moved, appendStateOf(deleted = false, keyAtPath = null, opened))
    }

    @Test
    fun `a path naming another file is Unknown where the link count cannot be read`() {
        assertEquals(AppendState.Unknown, appendStateOf(deleted = null, keyAtPath = other, opened))
        assertEquals(AppendState.Unknown, appendStateOf(deleted = null, keyAtPath = null, opened))
    }
}
