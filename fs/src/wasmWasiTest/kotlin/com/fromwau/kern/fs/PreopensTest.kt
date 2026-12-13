package com.fromwau.kern.fs

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.io.files.Path

class PreopensTest {
    @Test
    fun `the longest preopen owns a path`() {
        val preopens = listOf(Preopen(3, "/a"), Preopen(4, "/a/b"))
        assertEquals(WasiPath(4, "c"), resolveIn(preopens, Path("/a/b/c")))
        assertEquals(WasiPath(3, "bc"), resolveIn(preopens, Path("/a/bc")))
    }

    @Test
    fun `a later preopen wins a tie`() {
        val preopens = listOf(Preopen(3, "/data"), Preopen(4, "data"))
        assertEquals(WasiPath(4, "x"), resolveIn(preopens, Path("/data/x")))
    }

    @Test
    fun `a preopen named root or dot owns every path`() {
        assertEquals(WasiPath(3, "etc/hosts"), resolveIn(listOf(Preopen(3, "/")), Path("/etc/hosts")))
        assertEquals(WasiPath(3, "notes/a.txt"), resolveIn(listOf(Preopen(3, ".")), Path("notes/a.txt")))
    }

    @Test
    fun `the preopen itself is dot`() {
        val preopens = listOf(Preopen(3, "/tmp"))
        assertEquals(WasiPath(3, "."), resolveIn(preopens, Path("/tmp")))
        assertEquals(WasiPath(3, "."), resolveIn(preopens, Path("/tmp/")))
    }

    @Test
    fun `a relative path is read from the root`() {
        val preopens = listOf(Preopen(3, "/tmp"))
        assertNull(resolveIn(preopens, Path("notes/a.txt")))
        assertEquals(WasiPath(3, "x"), resolveIn(preopens, Path("tmp/x")))
    }

    @Test
    fun `a path under no preopen is null`() {
        val preopens = listOf(Preopen(3, "/tmp"))
        assertNull(resolveIn(preopens, Path("/tmpfile")))
        assertNull(resolveIn(preopens, Path("/elsewhere/a.txt")))
        assertNull(resolveIn(emptyList(), Path("/tmp/a.txt")))
    }
}
