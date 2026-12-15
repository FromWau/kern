package com.fromwau.kern.path

import kotlin.test.Test
import kotlin.test.assertNull
import kotlinx.io.files.Path as KotlinxPath

// The README's samples, run so they keep matching the API.
class ReadmeSnippets {
    @Test
    fun `the quick start reads the extension of a name`() {
        val archive = Path("a.tar.gz")
        check(archive.extensionOrNull() == OsString("gz"))
    }

    @Test
    fun `an absolute child replaces the path it is joined to`() {
        check(Path("a") / "/b" == Path("/b"))
    }

    @Test
    fun `the parent of a single name is the empty path`() {
        check(Path("a").parentOrNull() == Path(""))
    }

    @Test
    fun `paths that differ only in separators are equal`() {
        check(Path("a//b/") == Path("a/b"))
    }

    @Test
    fun `a name that is not UTF-8 has no exact text and one replacement character for people`() {
        val name: OsString? = OsString.fromEncodedBytesOrNull(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte()))
        // These bytes are not WTF-8, so a Windows host holds no such name.
        if (hostFlavour == Flavour.Windows) return assertNull(name)
        val path = Path(name!!)
        check(path.toStringOrNull() == null)
        check(path.toString() == "caf\uFFFD")
    }

    @Test
    fun `a path that is text crosses to kotlinx-io`() {
        check(Path("a").toKotlinxPathOrNull() == KotlinxPath("a"))
    }
}
