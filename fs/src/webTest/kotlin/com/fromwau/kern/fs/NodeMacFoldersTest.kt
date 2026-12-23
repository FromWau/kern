@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toNodeBuffer
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.io.Buffer
import kotlinx.io.readByteArray

private const val NO_MAC_CALLS = "skipped: this is neither Linux nor a macOS whose Node has node:ffi"
private const val NOT_LINUX = "skipped: the stand-in for macOS's calls is made of Linux's /proc"

/** The walk of [WalkPastPathMaxTest] through macOS's folder calls, which [fakeDarwin] makes on Linux. */
class WalkPastPathMaxThroughFfiTest : WalkPastPathMaxTest() {
    private val probe = newTempDir()
    private val probeLinks = TestLinks()
    private val fake = if (testHostOs == HostOs.Linux) fakeDarwin("arm64", "", nodeFs) else null

    override val pathMax: Int get() = 1024

    private val past = fake?.let {
        PastLimitLookups(assertNotNull(macFolderOpener(darwinCalls(it, "arm64"), knownLink(probe, probeLinks))))
    }

    override val lookups: WalkLookups? = past?.let { ByPathLookups(it, pathMax) }

    override fun ignoringCase(tellsListedNames: Boolean): WalkLookups? =
        past?.let { ByPathLookups(IgnoringCase(it, tellsListedNames), pathMax) }

    @AfterTest
    fun cleanUpProbe() {
        probeLinks.removeAll()
        probe.deleteTree()
        fake?.let { assertEquals("", leftOpen(it)) }
    }
}

// macOS's calls run here against a stand-in for node:ffi that carries each out with Linux's own, takes macOS's numbers
// for its flags and writes macOS's structs, so what kern makes of them is what it makes of macOS's.
class NodeMacFoldersTest {
    private val dir = newTempDir()
    private val links = TestLinks()

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    /** macOS's own calls on a macOS whose Node has `node:ffi`, and a stand-in as [scenario] says on Linux. */
    private fun systems(scenario: String): List<System> = when (testHostOs) {
        HostOs.Apple.MacOs -> listOfNotNull(
            nodeMacFoldersOrNull?.let { System("macOS", assertNotNull(macFolderOpener(it)), fake = null) },
        )
        HostOs.Linux -> listOf("arm64", "x64").map { arch ->
            val fake = fakeDarwin(arch, scenario, nodeFs)
            val calls = darwinCalls(fake, arch)
            System(arch, assertNotNull(macFolderOpener(calls, knownLink(dir, links))), fake)
        }
        else -> emptyList()
    }

    private class System(
        val name: String,
        val folders: FolderOpener,
        val fake: JsAny?,
    ) {
        fun assertAllClosed() {
            if (fake != null) assertEquals("", leftOpen(fake), name)
        }
    }

    @Test
    fun `a folder held open tells what Node tells of what is in it`() {
        val systems = systems("").ifEmpty { return println(NO_MAC_CALLS) }
        for (system in systems) {
            val inside = dir / system.name
            createDirectoriesRaw(inside / "sub")
            (inside / "f").writeRaw("content")
            links.make(inside / "l", Path("f"))

            checkNotNull(system.folders(inside, false, true)).use { folder ->
                assertEquals(setOf(OsString("sub"), OsString("f"), OsString("l")), folder.list().toSet())
                assertEquals(inside.realPath().assertSuccess(), folder.placeOrNull())
                assertEquals(ownFileInfoAt(inside / "f"), folder.statusOf(OsString("f")).info)
                assertEquals(ownFileInfoAt(inside / "l"), folder.statusOf(OsString("l")).info)
                assertEquals(fileInfoAt(inside / "l"), folder.infoThrough(OsString("l")))
                assertEquals(OsString("f"), folder.readLink(OsString("l")))
                val bytes = folder.openFile(OsString("l"), followLast = true, about = inside / "l").use { file ->
                    Buffer().also { val _ = file.readAtMostTo(it, 100L) }.readByteArray()
                }
                assertContentEquals("content".encodeToByteArray(), bytes)
                assertFailsWith<OsCallFailure> {
                    folder.openFile(OsString("l"), followLast = false, about = inside / "l")
                }
                assertFailsWith<NotRegularFileFailure> {
                    folder.openFile(OsString("sub"), followLast = false, about = inside / "sub")
                }
                assertFailsWith<OsCallFailure> { folder.open(Path("l"), followLast = false, toList = false) }
                assertFailsWith<OsCallFailure> { folder.open(Path("gone"), followLast = true, toList = true) }
            }

            system.assertAllClosed()
        }
    }

    @Test
    fun `a path refused with its links as too long is followed a link at a time and leaves nothing open`() {
        val systems = systems("refuses links").ifEmpty { return println(NO_MAC_CALLS) }
        val name = "n".repeat(200)
        val deep = dir / name / name / name / name
        createDirectoriesRaw(deep)
        (deep / "f").writeRaw("content")
        links.make(dir / "first", deep.folderOrDot())
        links.make(dir / "second", Path("first", name))
        links.make(dir / "file", Path("second", "f"))
        links.make(dir / "round", Path("round"))

        for (system in systems) {
            checkNotNull(system.folders(dir / "second", true, true)).use {
                assertEquals(listOf(OsString("f")), it.list())
            }
            checkNotNull(system.folders(dir, true, false)).use { folder ->
                assertEquals(7L, folder.infoThrough(OsString("file")).size)
                folder.openFile(OsString("file"), followLast = true, about = dir / "file").use { file ->
                    assertEquals(7L, file.info().size)
                }
                val failure = assertFailsWith<OsCallFailure> { folder.infoThrough(OsString("round")) }
                assertEquals(SystemCause.Loop, failure.ioCause)
            }

            system.assertAllClosed()
        }
    }

    @Test
    fun `calls that answer other than Node are not used`() {
        if (testHostOs != HostOs.Linux) return println(NOT_LINUX)
        val link = knownLink(dir, links)

        for (scenario in listOf("other layout", "other names", "other place", "follows links", "throws")) {
            val fake = fakeDarwin("arm64", scenario, nodeFs)
            assertNull(macFolderOpener(darwinCalls(fake, "arm64"), link), scenario)
            assertEquals("", leftOpen(fake), scenario)
        }
        assertNotNull(macFolderOpener(darwinCalls(fakeDarwin("arm64", "", nodeFs), "arm64"), link))
    }

    @Test
    fun `a stream that will not open or read fails the listing and leaves nothing open`() {
        if (testHostOs != HostOs.Linux) return println(NOT_LINUX)
        for (scenario in listOf("no stream", "unread stream")) {
            val fake = fakeDarwin("arm64", scenario, nodeFs)
            val calls = darwinCalls(fake, "arm64")
            val fd = calls.open(-2, Path("/").toNodeBuffer(), 0x1100000)

            assertEquals(5, calls.names(fd).errno, scenario)

            calls.close(fd)
            assertEquals("", leftOpen(fake), scenario)
        }
    }

    @Test
    fun `a failed open that leaves no errno is EIO and never descriptor 0`() {
        if (testHostOs != HostOs.Linux) return println(NOT_LINUX)
        val calls = darwinCalls(fakeDarwin("arm64", "no errno", nodeFs), "arm64")

        assertEquals(-5, calls.open(-2, (dir / "gone").toNodeBuffer(), 0))
    }

    @Test
    fun `without a library or leave to load it there are no folders`() {
        for (scenario in listOf("not loaded", "access denied")) {
            val opening = openMacFolders(fakeDarwin("arm64", scenario, nodeFs), "arm64")
            assertNull(opening.calls)
            assertEquals(scenario == "access denied", opening.denied)
        }
        assertNull(macFolderOpener(calls = null))
        if (testHostOs != HostOs.Apple.MacOs) assertNull(foldersPastLimitOrNull())
    }
}

/** A link in [folder] to a folder two names down, as macOS's `/etc` is one to `private/etc`. */
private fun knownLink(
    folder: Path,
    links: TestLinks,
): Path {
    val link = folder / "known"
    if (typeOrNull(link, followLinks = false) == null) {
        createDirectoriesRaw(folder / "private" / "known")
        links.make(link, Path("private", "known"))
    }
    return link
}

private fun darwinCalls(
    fake: JsAny,
    arch: String,
): MacFolderCalls = checkNotNull(openMacFolders(fake, arch).calls).unsafeCast<MacFolderCalls>()

/** The descriptors [fake] opened and no call closed. */
private fun leftOpen(fake: JsAny): String = js("[...fake.open].join(' ')")

/**
 * A stand-in for `node:ffi` on a macOS with an [arch] CPU, each call carried out by Linux through [fs] and `/proc`. It
 * takes a path as long as Linux does, which the tests on Linux make past that, and tells one under macOS's 1024 bytes.
 * [scenario] is what it does otherwise.
 */
private fun fakeDarwin(
    arch: String,
    scenario: String,
    fs: JsAny,
): JsAny = js(
    """(() => {
        const wide = arch === 'x64' ? '\u0024INODE64' : '';
        const PATH_MAX = 1024, LINUX_PATH_MAX = 4096, EIO = 5, ENAMETOOLONG = 36;
        const { O_DIRECTORY, O_NOFOLLOW } = fs.constants;
        const bigint = { bigint: true }, bytes = { encoding: 'buffer' };
        const open = new Set(), streams = new Map();
        let errno = 0;
        const refused = (code) => Object.assign(new Error('refused'), { errno: -code });
        const answer = (call) => {
            try {
                return call();
            } catch (e) {
                if (typeof e.errno !== 'number') throw e;
                errno = -e.errno;
                return -1;
            }
        };
        const isLink = (path) => { try { return fs.lstatSync(path).isSymbolicLink() } catch (e) { return false } };
        const at = (folder, path, followLast) => {
            const end = path.indexOf(0);
            if (end < 0) throw new Error('a path with no NUL');
            if (end >= LINUX_PATH_MAX) throw refused(ENAMETOOLONG);
            const name = path.toString('latin1', 0, end);
            const base = folder === -2 || name.startsWith('/') ? '' : '/proc/self/fd/' + folder + '/';
            if (scenario === 'refuses links') {
                const names = name.split('/');
                const last = followLast ? names.length : names.length - 1;
                for (let count = 1; count <= last; count++) {
                    const way = names.slice(0, count).join('/');
                    if (way && isLink(Buffer.from(base + way, 'latin1'))) throw refused(ENAMETOOLONG);
                }
            }
            return Buffer.from(base + name, 'latin1');
        };
        const write = (stats, b) => {
            if (b.length !== 144) throw new Error('a struct stat of ' + b.length);
            const from = scenario === 'other layout' ? 4 : 0;
            const second = BigInt(1000000000);
            b.writeInt32LE(Number(stats.dev), 0);
            b.writeUInt16LE(Number(stats.mode), 4);
            b.writeUInt16LE(Number(stats.nlink), 6);
            b.writeBigInt64LE(stats.ino, 8 + from);
            b.writeUInt32LE(Number(stats.uid), 16 + from);
            b.writeUInt32LE(Number(stats.gid), 20 + from);
            [stats.atimeNs, stats.mtimeNs, stats.ctimeNs, stats.birthtimeNs].forEach((time, index) => {
                b.writeBigInt64LE(time / second, 32 + 16 * index);
                b.writeBigInt64LE(time % second, 40 + 16 * index);
            });
            b.writeBigInt64LE(stats.size, 96);
        };
        const functions = {
            openat: (folder, path, flags) => answer(() => {
                if (scenario === 'throws') throw refused(EIO);
                const known = [[0x4, 0x800], [0x100, O_NOFOLLOW], [0x100000, O_DIRECTORY], [0x1000000, 0x80000],
                    [0x40000000, 0x200000]];
                let own = 0, left = flags;
                for (const [darwin, linux] of known) if (flags & darwin) { own |= linux; left &= ~darwin }
                if (left !== 0) throw new Error('flags unknown to macOS: ' + left.toString(16));
                if (scenario === 'follows links') own &= ~O_NOFOLLOW;
                const fd = fs.openSync(at(folder, path, !(flags & 0x100)), own);
                open.add(fd);
                return fd;
            }),
            close: (fd) => answer(() => { fs.closeSync(fd); open.delete(fd); return 0 }),
            ['fstatat' + wide]: (folder, path, b, flags) => answer(() => {
                const follows = flags !== 0x20;
                const target = at(folder, path, follows);
                write(follows ? fs.statSync(target, bigint) : fs.lstatSync(target, bigint), b);
                return 0;
            }),
            readlinkat: (folder, path, b, size) =>
                BigInt(answer(() => fs.readlinkSync(at(folder, path, false), bytes).copy(b, 0, 0, Number(size)))),
            ['fdopendir' + wide]: (fd) => {
                if (scenario === 'no stream') { errno = EIO; return BigInt(0) }
                const listed = fs.readdirSync('/proc/self/fd/' + fd, bytes);
                if (scenario === 'other names') listed.pop();
                const names = [Buffer.from('.'), Buffer.from('..'), ...listed];
                streams.set(fd, names);
                return BigInt(fd);
            },
            ['readdir_r' + wide]: (stream, entry, result) => {
                if (scenario === 'unread stream') return EIO;
                const name = streams.get(Number(stream)).shift();
                result.writeBigUInt64LE(BigInt(name ? 1 : 0), 0);
                if (!name) return 0;
                entry.fill(255);
                entry.writeUInt16LE(name.length, 18);
                name.copy(entry, 21);
                return 0;
            },
            closedir: (stream) => functions.close(Number(stream)),
            fgetattrlist: (fd, asked, b, size, options) => answer(() => {
                const wanted = '0500000000000008' + '00'.repeat(16);
                if (asked.toString('hex') !== wanted) throw new Error('another attribute');
                const path = fs.readlinkSync('/proc/self/fd/' + fd, bytes);
                if (path.length >= PATH_MAX) throw refused(28);
                const place = scenario === 'other place' ? Buffer.from('/other') : path;
                const told = Buffer.concat([place, Buffer.alloc(1)]);
                b.writeUInt32LE(12 + told.length, 0);
                b.writeInt32LE(8, 4);
                b.writeUInt32LE(told.length, 8);
                told.copy(b, 12);
                return 0;
            }),
            __error: () => BigInt(1),
        };
        return {
            open,
            getInt32: () => scenario === 'no errno' ? 0 : errno,
            dlopen: (library, definitions) => {
                if (scenario === 'access denied' || scenario === 'not loaded' || library !== 'libSystem.B.dylib') {
                    throw Object.assign(new Error('refused'), {
                        code: scenario === 'access denied' ? 'ERR_ACCESS_DENIED' : 'ERR_DLOPEN_FAILED',
                    });
                }
                for (const name of Object.keys(definitions)) if (!functions[name]) throw new Error('no symbol ' + name);
                return { functions };
            },
        };
    })()""",
)
