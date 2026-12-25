@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

// The Windows calls run here against a stand-in for node:ffi that logs each native call with its arguments, a buffer
// as its bytes in hex and a pointer as p and its hex, so the layouts and the order of the calls are pinned off Windows.
class NodeWindowsCallsTest {
    @Test
    fun `a lock is NtLockFile on the descriptor's handle over the whole file, exclusive and without waiting`() {
        val fake = fakeFfi("lock")

        assertEquals(0, windows(fake).tryLock(3))

        assertEquals(
            listOf(
                "osHandle(3)",
                "NtLockFile(p7, null, null, null, $STATUS_BLOCK, $OFFSET_ZERO, $WHOLE_LENGTH, 0, 1, 1)",
            ),
            callsAfterOpening(fake),
        )
    }

    @Test
    fun `a lock another handle holds answers ERROR_LOCK_VIOLATION, which is busy`() {
        val fake = fakeFfi("lock not granted")

        val code = windows(fake).tryLock(3)

        assertEquals(ERROR_LOCK_VIOLATION, code)
        assertEquals("RtlNtStatusToDosError(${STATUS_LOCK_NOT_GRANTED})", callsAfterOpening(fake).last())
        assertEquals(OsLock.Busy(holderPid = null), windowsLockOutcome(code, Path("app.lock")))
    }

    @Test
    fun `a lock refused for another reason fails with that Windows error`() {
        val failed = assertIs<OsLock.Failed>(windowsLockOutcome(ERROR_ACCESS_DENIED, Path("app.lock")))
        assertEquals("app.lock: windows error 5", failed.failure.message)
        assertNull(windowsLockOutcome(0, Path("app.lock")))
    }

    @Test
    fun `an unlock is NtUnlockFile over the same range`() {
        val fake = fakeFfi("lock")

        assertEquals(0, windows(fake).unlock(3))

        assertEquals(
            listOf("osHandle(3)", "NtUnlockFile(p7, $STATUS_BLOCK, $OFFSET_ZERO, $WHOLE_LENGTH, 0)"),
            callsAfterOpening(fake),
        )
    }

    @Test
    fun `a descriptor with no handle answers ERROR_INVALID_HANDLE and locks nothing`() {
        val fake = fakeFfi("no handle")

        val calls = windows(fake)

        assertEquals(ERROR_INVALID_HANDLE, calls.tryLock(3))
        assertEquals(ERROR_INVALID_HANDLE, calls.setModifiedTime(3, "1"))

        assertEquals(listOf("osHandle(3)", "osHandle(3)"), callsAfterOpening(fake))
    }

    @Test
    fun `a POSIX rename opens the entry itself for delete and reads the error right after the rename call`() {
        val fake = fakeFfi("rename refused")

        assertEquals(ERROR_ACCESS_DENIED, windows(fake).renamePosix("a", "b"))

        // Flags 3 at 0, no root folder at 8, the name's 2 bytes at 16, the name from 20, then a NUL.
        val info = "03000000" + "00000000" + "0000000000000000" + "02000000" + "6200" + "0000"
        assertEquals(
            listOf(
                "CreateFileW($WIDE_A, $DELETE_AND_SYNCHRONIZE, 7, null, 3, $ENTRY_ITSELF, null)",
                "SetFileInformationByHandle(p9, 22, $info, 24)",
                "GetLastError()",
                "CloseHandle(p9)",
            ),
            callsAfterOpening(fake),
        )
    }

    @Test
    fun `a rename that refuses a taken name gives MoveFileExW no flag and reads the error right after`() {
        val fake = fakeFfi("rename refused")

        assertEquals(ERROR_ACCESS_DENIED, windows(fake).renameNoReplace("a", "b"))

        assertEquals(listOf("MoveFileExW($WIDE_A, $WIDE_B, 0)", "GetLastError()"), callsAfterOpening(fake))
        assertEquals(0, windows(fakeFfi("lock")).renameNoReplace("a", "b"))
    }

    @Test
    fun `an open Windows refuses answers its error from the very next call`() {
        val fake = fakeFfi("open refused")

        assertEquals(ERROR_FILE_NOT_FOUND, windows(fake).setModifiedTimeAt("a", "1"))

        assertEquals(
            listOf("CreateFileW($WIDE_A, 256, 7, null, 3, $BACKUP_SEMANTICS, null)", "GetLastError()"),
            callsAfterOpening(fake),
        )
    }

    @Test
    fun `a failed call whose last error reads 0 answers ERROR_GEN_FAILURE, never success`() {
        assertEquals(ERROR_GEN_FAILURE, windows(fakeFfi("rename refused silently")).renamePosix("a", "b"))
        assertEquals(ERROR_GEN_FAILURE, windows(fakeFfi("open refused silently")).setModifiedTimeAt("a", "1"))
        assertEquals(ERROR_GEN_FAILURE, windows(fakeFfi("open refused silently")).renamePosix("a", "b"))
    }

    @Test
    fun `a modification time is a FILETIME passed alone, leaving the creation and access times`() {
        val fake = fakeFfi("lock")

        assertEquals(0, windows(fake).setModifiedTime(3, "133000000000000000"))

        assertEquals(listOf("osHandle(3)", "SetFileTime(p7, null, null, 0080209bcb82d801)"), callsAfterOpening(fake))
    }

    @Test
    fun `a time set at a path closes the handle it opened`() {
        val fake = fakeFfi("open")

        assertEquals(0, windows(fake).setModifiedTimeAt("a", "133000000000000000"))

        assertEquals(
            listOf(
                "CreateFileW($WIDE_A, 256, 7, null, 3, $BACKUP_SEMANTICS, null)",
                "SetFileTime(p9, null, null, 0080209bcb82d801)",
                "CloseHandle(p9)",
            ),
            callsAfterOpening(fake),
        )
    }

    @Test
    fun `a symlink may be made unprivileged and is marked as a link to a folder where it is one`() {
        val fake = fakeFfi("lock")
        val calls = windows(fake)

        assertEquals(0, calls.makeSymlink("a", "b", folder = true))
        assertEquals(0, calls.makeSymlink("a", "b", folder = false))

        assertEquals(
            listOf("CreateSymbolicLinkW($WIDE_A, $WIDE_B, 3)", "CreateSymbolicLinkW($WIDE_A, $WIDE_B, 2)"),
            callsAfterOpening(fake),
        )
    }

    @Test
    fun `a file owned by the token user or by its default owner is mine and any other owner is not`() {
        assertEquals(1, windows(fakeFfi("owner user")).ownedByMe("a"))
        assertEquals(1, windows(fakeFfi("owner default")).ownedByMe("a"))
        assertEquals(0, windows(fakeFfi("owner other")).ownedByMe("a"))
    }

    @Test
    fun `the owner is read through a handle opened for READ_CONTROL and its descriptor is freed`() {
        val fake = fakeFfi("owner user")

        val _ = windows(fake).ownedByMe("a")

        val calls = callsAfterOpening(fake)
        assertTrue("CreateFileW($WIDE_A, 131072, 7, null, 3, $BACKUP_SEMANTICS, null)" in calls, "$calls")
        assertTrue(calls.any { it.startsWith("GetSecurityInfo(p9, 1, 1, ") }, "$calls")
        assertEquals("LocalFree(p900)", calls.last())
    }

    @Test
    fun `an owner that cannot be read is unknown`() {
        assertEquals(-1, windows(fakeFfi("owner unreadable")).ownedByMe("a"))
    }

    @Test
    fun `a file with no owner is unknown and its descriptor is freed`() {
        val fake = fakeFfi("owner none")

        assertEquals(-1, windows(fake).ownedByMe("a"))

        assertEquals("LocalFree(p900)", callsAfterOpening(fake).last())
    }

    @Test
    fun `a DACL is copied with its protection from inheritance and its descriptor freed`() {
        val protected = fakeFfi("dacl protected")
        val inherited = fakeFfi("dacl inherited")

        assertTrue(windows(protected).copyDacl("a", "b"))
        assertTrue(windows(inherited).copyDacl("a", "b"))

        assertEquals("SetSecurityInfo(p9, 1, 2147483652, null, null, p300, null)", setCall(protected))
        assertEquals("SetSecurityInfo(p9, 1, 536870916, null, null, p300, null)", setCall(inherited))
        assertEquals("LocalFree(p900)", callsAfterOpening(protected).last())
    }

    @Test
    fun `a file with no DACL leaves the temp the one it inherited`() {
        val fake = fakeFfi("dacl absent")

        assertTrue(windows(fake).copyDacl("a", "b"))

        assertNull(setCall(fake))
    }

    @Test
    fun `a DACL Windows will not set is not copied`() {
        assertFalse(windows(fakeFfi("dacl refused")).copyDacl("a", "b"))
    }

    @Test
    fun `a full path is what GetFullPathNameW writes, and null where it fails`() {
        assertEquals("C:\\a", windows(fakeFfi("full path")).fullPath("a"))
        assertNull(windows(fakeFfi("lock")).fullPath("a"))
    }

    @Test
    fun `a permission model that refuses dlopen leaves no calls and says so`() {
        val opening = openWindows(fakeFfi("access denied"))

        assertNull(opening.calls)
        assertTrue(opening.denied)
    }

    @Test
    fun `a library that will not load or a Node without uv_get_osfhandle leaves no calls`() {
        val notLoaded = openWindows(fakeFfi("not loaded"))
        val noHandles = openWindows(fakeFfi("no uv_get_osfhandle"))

        assertNull(notLoaded.calls)
        assertFalse(notLoaded.denied)
        assertNull(noHandles.calls)
        assertFalse(noHandles.denied)
    }

    @Test
    fun `a link target that is not UTF-8 is InvalidName NotUtf8 where Node would store it changed`() {
        val link = Path("link")

        for (name in oddNames()) {
            val failure = notUtf8Target(link, Path(name))
            assertEquals(FileError.InvalidName(link, NameProblem.NotUtf8), writeFailed(link, failure))
        }
        assertNull(notUtf8Target(link, Path("b.txt")))
    }

    private fun windows(fake: JsAny): WindowsCalls = checkNotNull(windowsCallsOf(fake))

    // Opening resolves uv_get_osfhandle through the process's own module, which every test does the same way.
    private fun callsAfterOpening(fake: JsAny): List<String> =
        callLog(fake).split('\n').drop(OPENING_CALLS).filter { it.isNotEmpty() }

    private fun setCall(fake: JsAny): String? = callsAfterOpening(fake).firstOrNull { it.startsWith("SetSecurityInfo") }
}

private const val OPENING_CALLS = 2
private const val STATUS_BLOCK = "00000000000000000000000000000000"
private const val OFFSET_ZERO = "0000000000000000"
private const val WHOLE_LENGTH = "ffffffffffffffff"
private const val STATUS_LOCK_NOT_GRANTED = 3221225557L
private const val ERROR_ACCESS_DENIED = 5
private const val ERROR_FILE_NOT_FOUND = 2
private const val ERROR_INVALID_HANDLE = 6
private const val ERROR_GEN_FAILURE = 31
private const val DELETE_AND_SYNCHRONIZE = 1114112
private const val BACKUP_SEMANTICS = 33554432
private const val ENTRY_ITSELF = 35651584
private const val WIDE_A = "61000000"
private const val WIDE_B = "62000000"

/** The calls [fake] logged, one a line. */
private fun callLog(fake: JsAny): String = js("fake.log.join('\\n')")

/**
 * A stand-in for `node:ffi` whose native calls answer as [scenario] says: kernel32's open gives handle 9, a
 * descriptor's handle is 7, the token's user SID sits at 0x100 and its default owner at 0x200, a security descriptor
 * at 0x900 and its DACL at 0x300.
 */
private fun fakeFfi(scenario: String): JsAny = js(
    """(() => {
        const log = [];
        const ones = BigInt.asUintN(64, BigInt(-1));
        const describe = (value) => value === null || value === undefined ? 'null'
            : typeof value === 'bigint' ? 'p' + value.toString(16)
            : Buffer.isBuffer(value) ? value.toString('hex') : String(value);
        const setPointer = (cell, value) => { if (cell) cell.writeBigUInt64LE(BigInt(value), 0) };
        const owner = { 'owner user': 0x100, 'owner default': 0x200, 'owner other': 0x500, 'owner none': 0 }[scenario];
        const control = { 'dacl protected': 0x1004, 'dacl inherited': 4, 'dacl refused': 4 }[scenario] || 0;
        const answers = {
            GetModuleHandleW: BigInt(0x400000),
            GetProcAddress: scenario === 'no uv_get_osfhandle' ? BigInt(0) : BigInt(0x1234),
            osHandle: scenario === 'no handle' ? ones : BigInt(7),
            CreateFileW: scenario.startsWith('open refused') ? ones : BigInt(9),
            GetLastError: scenario.endsWith('silently') ? 0 : scenario === 'open refused' ? 2 : 5,
            NtLockFile: scenario === 'lock not granted' ? 0xC0000055 : 0,
            NtUnlockFile: 0,
            RtlNtStatusToDosError: (status) => status === 0xC0000055 ? 33 : 317,
            SetFileTime: 1,
            SetFileInformationByHandle: scenario.startsWith('rename refused') ? 0 : 1,
            MoveFileExW: scenario.startsWith('rename refused') ? 0 : 1,
            CreateSymbolicLinkW: 1,
            CloseHandle: 1,
            LocalFree: BigInt(0),
            GetCurrentProcess: ones,
            GetFullPathNameW: (text, size, out) => {
                if (scenario !== 'full path') return 0;
                out.write('C:\\a', 0, 'utf16le');
                return 4;
            },
            OpenProcessToken: (process, access, cell) => { setPointer(cell, 0x77); return 1 },
            GetTokenInformation: (token, type, data, size, needed) => {
                needed.writeUInt32LE(16, 0);
                if (data === null) return 0;
                setPointer(data, type === 1 ? 0x100 : 0x200);
                return 1;
            },
            GetSecurityInfo: (handle, type, information, ownerCell, group, daclCell, sacl, descriptorCell) => {
                if (scenario === 'owner unreadable') return 5;
                if (owner !== undefined) setPointer(ownerCell, owner);
                setPointer(daclCell, 0x300);
                setPointer(descriptorCell, 0x900);
                return 0;
            },
            GetSecurityDescriptorControl: (descriptor, bits, revision) => { bits.writeUInt16LE(control, 0); return 1 },
            SetSecurityInfo: scenario === 'dacl refused' ? 5 : 0,
            EqualSid: (first, second) => first === second ? 1 : 0,
        };
        const call = (name) => (...args) => {
            log.push(name + '(' + args.map(describe).join(', ') + ')');
            const answer = answers[name];
            return typeof answer === 'function' ? answer(...args) : answer;
        };
        return {
            log,
            dlopen: (path, definitions) => {
                if (scenario === 'access denied' || scenario === 'not loaded') {
                    const refusal = new Error('refused');
                    refusal.code = scenario === 'access denied' ? 'ERR_ACCESS_DENIED' : 'ERR_DLOPEN_FAILED';
                    throw refusal;
                }
                const functions = {};
                for (const name of Object.keys(definitions)) functions[name] = call(name);
                return { lib: { toFunction: (pointer, signature) => call('osHandle') }, functions };
            },
        };
    })()""",
)
