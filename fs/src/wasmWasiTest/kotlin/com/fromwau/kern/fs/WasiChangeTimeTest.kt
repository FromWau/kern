package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.time.Instant

class WasiChangeTimeTest {
    @Test
    fun `a copy whose change time is the source modification time hides no edit under WASI`() {
        // wasmtime reports a file's birth time as its change time, which macOS moves back to an older modifiedAt.
        val at = Instant.parse("2001-02-03T04:05:06Z")
        val source = WalkEntry.File(Path("/src/a.txt"), Path("a.txt"), size = 1, modifiedAt = at, viaLink = false)
        val copy = FileInfo(
            type = FileType.Regular,
            size = 1,
            modifiedAt = at,
            changedAt = at,
            permissions = null,
            ownedByMe = true,
            links = 1,
        )

        assertFalse(copy.mayHideEditOf(source))
    }
}
