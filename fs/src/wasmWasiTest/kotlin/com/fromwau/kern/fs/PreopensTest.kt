package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.fromSystemBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PreopensTest {
    @Test
    fun `the longest preopen owns a path`() {
        val preopens = listOf(Preopen(3, OsString("/a")), Preopen(4, OsString("/a/b")))
        assertEquals(WasiPath(4, OsString("c")), resolveIn(preopens, Path("/a/b/c")))
        assertEquals(WasiPath(3, OsString("bc")), resolveIn(preopens, Path("/a/bc")))
    }

    @Test
    fun `a later preopen wins a tie`() {
        val preopens = listOf(Preopen(3, OsString("/data")), Preopen(4, OsString("data")))
        assertEquals(WasiPath(4, OsString("x")), resolveIn(preopens, Path("/data/x")))
    }

    @Test
    fun `a preopen named root or dot owns every path`() {
        assertEquals(
            WasiPath(3, OsString("etc/hosts")),
            resolveIn(listOf(Preopen(3, OsString("/"))), Path("/etc/hosts")),
        )
        assertEquals(
            WasiPath(3, OsString("notes/a.txt")),
            resolveIn(listOf(Preopen(3, OsString("."))), Path("notes/a.txt")),
        )
    }

    @Test
    fun `the preopen itself is dot`() {
        val preopens = listOf(Preopen(3, OsString("/tmp")))
        assertEquals(WasiPath(3, OsString(".")), resolveIn(preopens, Path("/tmp")))
        assertEquals(WasiPath(3, OsString(".")), resolveIn(preopens, Path("/tmp/")))
    }

    @Test
    fun `a relative path is read from the root`() {
        val preopens = listOf(Preopen(3, OsString("/tmp")))
        assertNull(resolveIn(preopens, Path("notes/a.txt")))
        assertEquals(WasiPath(3, OsString("x")), resolveIn(preopens, Path("tmp/x")))
    }

    @Test
    fun `a path under no preopen is null`() {
        val preopens = listOf(Preopen(3, OsString("/tmp")))
        assertNull(resolveIn(preopens, Path("/tmpfile")))
        assertNull(resolveIn(preopens, Path("/elsewhere/a.txt")))
        assertNull(resolveIn(emptyList(), Path("/tmp/a.txt")))
    }

    @Test
    fun `a preopen whose name is not UTF-8 owns the paths below it`() {
        val name = OsString.fromSystemBytes(byteArrayOf(0x2F, 0x64, 0xE9.toByte()))
        val preopens = listOf(Preopen(3, name))
        assertEquals(WasiPath(3, OsString("x")), resolveIn(preopens, Path(name + "/x")))
    }

    @Test
    fun `a folder above a preopen leads to it`() {
        val preopens = listOf(Preopen(3, OsString("/a/b")))
        assertTrue(leadsToAPreopen(preopens, Path("/a")))
        assertFalse(leadsToAPreopen(preopens, Path("/ab")))
        assertFalse(leadsToAPreopen(preopens, Path("/a/b")))
    }
}
