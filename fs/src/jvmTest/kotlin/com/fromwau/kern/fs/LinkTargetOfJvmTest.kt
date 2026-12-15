package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import kotlin.test.Test
import kotlin.test.assertEquals

/** Android reads a link's target twice, its bytes through java.nio and its trailing slash through `Os.readlink`. */
class LinkTargetOfJvmTest {
    @Test
    fun `the text read keeps its trailing slash where it is the same target`() {
        assertEquals(OsString("sub/"), linkTargetOf(OsString("sub"), "sub/"))
        assertEquals(OsString("a/sub//"), linkTargetOf(OsString("a/sub"), "a/sub//"))
    }

    @Test
    fun `a link replaced between the reads answers the bytes java nio read`() {
        assertEquals(OsString("sub"), linkTargetOf(OsString("sub"), "other/"))
    }

    @Test
    fun `a target that is not text answers the bytes java nio read`() {
        assertEquals(OsString("caf"), linkTargetOf(OsString("caf"), "caf${Char(0xFFFD)}/"))
    }

    @Test
    fun `without a text read the bytes java nio read are the target`() {
        assertEquals(OsString("sub"), linkTargetOf(OsString("sub"), null))
        assertEquals(OsString("/"), linkTargetOf(OsString("/"), "/"))
    }
}
