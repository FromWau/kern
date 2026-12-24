@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.SIGKILL
import platform.posix.getenv
import platform.posix.kill
import platform.posix.system

/** Where [WalkMountsLinuxTest] made its mounts, set only in the namespace it runs an inner test in. */
private const val MOUNTS = "KERN_FS_TEST_MOUNTS"

/** Walks over mounts, each made in a user namespace of its own, so without being root. */
class WalkMountsLinuxTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    private fun inNamespace(
        inner: String,
        setup: String,
    ) {
        if (inTestNamespace) return
        val log = dir / "namespace.log"
        if (!canUnshare(log)) return println("skipped: no user namespace can be made here")
        val filter = "com.fromwau.kern.fs.WalkMountsLinuxTest.$inner"

        val status = runTestAsNamespaceRoot(filter, log, "export $MOUNTS=\"\$1\" && $setup", dir.toString())

        assertEquals(0, status, log.readRaw())
    }

    /** The folder the outer test handed over, or null in that test's own process. */
    private fun mounts(): Path? = getenv(MOUNTS)?.toKString()?.takeIf { inTestNamespace }?.let(::Path)

    @Test
    fun `a root in another mount namespace is walked there`() = inNamespace(
        "walks a root in another mount namespace",
        "mkdir -p \"\$1/app/root/sub\" \"\$1/app/other\" && " +
            "echo host | tee \"\$1/app/root/sub/host\" \"\$1/app/other/host\" >&2 && " +
            "{ unshare -m sh -c 'mount -t tmpfs t \"\$1/app\" && cd \"\$1/app\" && mkdir -p root/sub other only && " +
            "echo f > only/f && echo f > root/sub/f && echo o > other/o && ln -s sub/f root/file && " +
            "ln -s ../other root/up && " +
            "ln -s ../other/o root/upFile && ln -s \"\$1/app/root/sub/host\" root/host && " +
            "echo \$\$ > \"\$1/pid.new\" && mv \"\$1/pid.new\" \"\$1/pid\" && " +
            "exec timeout 30 sleep 30' sh \"\$1\" & } && " +
            "for i in \$(seq 100); do [ -e \"\$1/pid\" ] || sleep 0.05; done && [ -e \"\$1/pid\" ]",
    )

    @Test
    fun `walks a root in another mount namespace`() {
        val at = mounts() ?: return
        val pid = (at / "pid").readRaw().trim()
        val root = Path("/proc/$pid/root$at/app/root")
        try {
            val inside = root.walkTopDown(Symlinks.Inside).assertSuccess().map { it.assertSuccess() }.toList()
            val anywhere = root.walkTopDown(Symlinks.Anywhere).assertSuccess().toList()

            val outside = listOf("up", "upFile").map { WalkEntry.Skipped(root / it, Path(it), WalkSkip.LeadsOutside) }
            // An absolute link is read in this namespace, where another folder is at the root's path.
            val hosts = WalkEntry.Skipped(root / "host", Path("host"), WalkSkip.Changed)
            val skipped = inside.filterIsInstance<WalkEntry.Skipped>().sortedBy { it.relative.toString() }
            assertEquals(listOf(hosts) + outside, skipped)
            val files = inside.filterIsInstance<WalkEntry.File>()
            assertEquals(listOf(Path("file"), Path("sub", "f")), files.map { it.relative })
            assertEquals(listOf("f\n", "f\n"), files.map { it.readText().assertSuccess() })
            // The host has another folder at the path the link's one has there.
            val failed = anywhere.filterIsInstance<Result.Error<WalkFailure>>().map { it.error.relative }
            assertEquals(listOf(Path("up")), failed)

            val only = Path("/proc/$pid/root$at/app/only")
            assertEquals(1, only.walkTopDown().assertSuccess().count())
            val mirrored = (at / "dst").writer().assertSuccess().use { only.mirrorTo(it) }
            assertEquals(Err(FileError.NotFound(only)), mirrored)
        } finally {
            kill(pid.toInt(), SIGKILL)
        }
    }

    @Test
    fun `a mount in a folder mounted while the walk ran is walked`() =
        inNamespace("walks what is mounted while it runs", "mkdir -p \"\$1/root/a/b\"")

    @Test
    fun `walks what is mounted while it runs`() {
        val at = mounts() ?: return
        val waiting = ArrayDeque(
            listOf(at / "root" / "a" to "mkdir b b/c", at / "root" / "a" / "b" to "mkdir c && echo f > c/f"),
        )
        // Each is mounted over once the walk looked at it, and before it is opened.
        val lookups = HookedFolders(before = { call, path ->
            val next = waiting.firstOrNull()
            if (call == HeldCall.Open && path == next?.first) {
                waiting.removeFirst()
                check(system("mount -t tmpfs t '$path' && cd '$path' && ${next.second}") == 0)
            }
        })

        val walked = (at / "root").walkTopDownWith(lookups, Symlinks.Inside).assertSuccess()
            .map { it.assertSuccess().relative }.toList()

        assertEquals(emptyList(), waiting, "a mount was never made")
        val c = Path("a", "b", "c")
        assertEquals(listOf(Path("a"), Path("a", "b"), c, c / "f"), walked)
    }

    private fun inFolderIgnoringCase(inner: String) = inNamespace(
        inner,
        "mkdir \"\$1/m\" && { mount -t tmpfs -o casefold t \"\$1/m\" && mkdir \"\$1/m/d\" && " +
            "chattr +F \"\$1/m/d\" || rm -rf \"\$1/m/d\"; }",
    )

    /** The folder that ignores case, or null in the outer test's process and where there is none. */
    private fun folderIgnoringCase(): Path? {
        val folder = (mounts() ?: return null) / "m" / "d"
        if (folder.exists()) return folder
        println("skipped: this kernel has no tmpfs that ignores case")
        return null
    }

    @Test
    fun `a link that spells a folder in another case leads to that folder where the folder ignores case`() =
        inFolderIgnoringCase("walks a folder that ignores case")

    @Test
    fun `walks a folder that ignores case`() {
        val folder = folderIgnoringCase() ?: return
        assertCaseTellsNoFoldersApart(folder)
        assertCaseLeadsNoLinkOut(folder)
        assertCaseListsAFolderOnceForAllLinks(folder)
        assertDotlessIsAnotherName(folder)
        assertOnlyADoubtfulLinkFails(folder)
        assertCaseHidesNoExcludedFile(folder)
        assertAChangeOfCaseHidesNoExcludedFile(folder)
        assertUnlistableWayHidesNothingExcluded(folder)
        assertUnlistableWayLetsNoLinkIn(folder)
        assertUntoldSpellingFails(folder)
    }

    @Test
    fun `no spelling hides what is excluded where the folder ignores case`() =
        inFolderIgnoringCase("walks a folder that ignores case by every spelling")

    @Test
    fun `walks a folder that ignores case by every spelling`() {
        val folder = folderIgnoringCase() ?: return
        assertNoSpellingHidesWhatIsExcluded(folder, isFolder = false, all = true)
        assertNoSpellingHidesWhatIsExcluded(folder, isFolder = true, all = true)
    }

    @Test
    fun `a key for each spelling hides nothing excluded where the folder ignores case`() =
        inFolderIgnoringCase("walks a folder that ignores case with a key for each spelling")

    @Test
    fun `walks a folder that ignores case with a key for each spelling`() {
        assertKeysBySpellingHideNothingExcluded(folderIgnoringCase() ?: return)
    }
}
