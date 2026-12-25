@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path

/**
 * The Windows calls kern makes through `node:ffi` where Node's `fs` falls short, as kern's mingw build makes them.
 * Each answers 0 or the Win32 error code it failed with. A name is one as [windowsNameOf] spells it.
 */
internal external interface WindowsCalls : JsAny {
    /**
     * Takes an exclusive lock on the whole file open as [fd] without waiting, with `NtLockFile` on its handle: the
     * byte range lock `LockFileEx` takes, which every other handle is refused, those of this process too.
     * `ERROR_LOCK_VIOLATION` when another handle holds it.
     */
    fun tryLock(fd: Int): Int

    /** Lets go of the lock [tryLock] took on [fd]. */
    fun unlock(fd: Int): Int

    /** Sets the modification time of the file open as [fd] to [ticks], FILETIME's ticks as a decimal number. */
    fun setModifiedTime(
        fd: Int,
        ticks: String,
    ): Int

    /** Sets the modification time of the file at [name], a link followed, to [ticks], as [setModifiedTime]. */
    fun setModifiedTimeAt(
        name: String,
        ticks: String,
    ): Int

    /** Renames the entry at [from] itself over [to] with POSIX semantics, as mingw's `RenamePosix` does. */
    fun renamePosix(
        from: String,
        to: String,
    ): Int

    /** Renames [from] to [to] with `MoveFileExW` and no flag, which refuses anything at [to], as mingw's does. */
    fun renameNoReplace(
        from: String,
        to: String,
    ): Int

    /** Makes [link] a symlink storing [target] as given, one marked as a link to a [folder] or to a file. */
    fun makeSymlink(
        link: String,
        target: String,
        folder: Boolean,
    ): Int

    /**
     * 1 where the owner of the file at [name], a link followed, is this process's token user or its default owner, as
     * [ownedByToken] decides; 0 where it is another; -1 where either cannot be read or the file has no owner.
     */
    fun ownedByMe(name: String): Int

    /** Gives [to] the DACL of [from], as mingw's `copyDacl` does; false where one could not be read or set. */
    fun copyDacl(
        from: String,
        to: String,
    ): Boolean

    /** What `GetFullPathNameW` makes of [text], or null when it fails. */
    fun fullPath(text: String): String?
}

/** `ERROR_LOCK_VIOLATION`, which [WindowsCalls.tryLock] answers for a lock another handle holds. */
internal const val ERROR_LOCK_VIOLATION = 33

/** `ERROR_FILE_EXISTS` and [ERROR_ALREADY_EXISTS], either of which a rename that refuses a taken name answers. */
internal const val ERROR_FILE_EXISTS = 80
internal const val ERROR_ALREADY_EXISTS = 183

/** `ERROR_DIR_NOT_EMPTY`, which a POSIX rename onto a folder that holds entries answers. */
internal const val ERROR_DIR_NOT_EMPTY = 145

/** [windowsFailure] of the error [code] a [WindowsCalls] call answered. */
internal fun windowsFailure(
    code: Int,
    about: Path,
): OsCallFailure = windowsFailure(code.toUInt(), about)

/**
 * [path] as the wide Windows calls take it, as mingw's `windowsName` spells it: made full by [calls], behind `\\?\`,
 * and as written behind that prefix already or where Windows cannot make it full.
 */
internal fun windowsNameOf(
    path: Path,
    calls: WindowsCalls,
): String {
    val written = path.windowsSpelling()
    if (path.isVerbatim()) return written
    return calls.fullPath(written)?.let(::verbatimOf) ?: written
}

/** The Windows calls [ffi], a `node:ffi` module or a stand-in for one, opens; for tests. */
internal fun windowsCallsOf(ffi: JsAny): WindowsCalls? = openWindows(ffi).calls?.unsafeCast<WindowsCalls>()

// node.exe exports libuv's uv_get_osfhandle, the CRT's _get_osfhandle that Node's descriptors belong to; Windows
// refuses dlopen(null), so it is found through the module handle of the process's own image. NtLockFile and
// NtUnlockFile answer an NTSTATUS themselves, where LockFileEx leaves its error to GetLastError, which the work between
// two node:ffi calls may replace; any other call reads GetLastError in the very next node:ffi call. Every struct is
// that of a 64-bit Windows: IO_STATUS_BLOCK is 16 bytes, and FILE_RENAME_INFO keeps its handle at 8, its length at 16
// and its name from 20.
internal fun openWindows(ffi: JsAny): FfiOpening = js(
    """(() => {
        const pointer = 'pointer', buffer = 'buffer', u32 = 'uint32', i32 = 'int32';
        const kernel32 = {
            GetModuleHandleW: { arguments: [pointer], return: pointer },
            GetProcAddress: { arguments: [pointer, 'string'], return: pointer },
            GetLastError: { arguments: [], return: u32 },
            CreateFileW: { arguments: [buffer, u32, u32, pointer, u32, u32, pointer], return: pointer },
            CloseHandle: { arguments: [pointer], return: i32 },
            SetFileTime: { arguments: [pointer, pointer, pointer, buffer], return: i32 },
            SetFileInformationByHandle: { arguments: [pointer, i32, buffer, u32], return: i32 },
            MoveFileExW: { arguments: [buffer, buffer, u32], return: i32 },
            CreateSymbolicLinkW: { arguments: [buffer, buffer, u32], return: 'uint8' },
            GetFullPathNameW: { arguments: [buffer, u32, buffer, pointer], return: u32 },
            GetCurrentProcess: { arguments: [], return: pointer },
            LocalFree: { arguments: [pointer], return: pointer },
        };
        const ntdll = {
            NtLockFile: {
                arguments: [pointer, pointer, pointer, pointer, buffer, buffer, buffer, u32, 'uint8', 'uint8'],
                return: u32,
            },
            NtUnlockFile: { arguments: [pointer, buffer, buffer, buffer, u32], return: u32 },
            RtlNtStatusToDosError: { arguments: [u32], return: u32 },
        };
        const advapi32 = {
            OpenProcessToken: { arguments: [pointer, u32, buffer], return: i32 },
            GetTokenInformation: { arguments: [pointer, i32, buffer, u32, buffer], return: i32 },
            GetSecurityInfo: { arguments: [pointer, i32, u32, buffer, buffer, buffer, buffer, buffer], return: u32 },
            SetSecurityInfo: { arguments: [pointer, i32, u32, pointer, pointer, pointer, pointer], return: u32 },
            GetSecurityDescriptorControl: { arguments: [pointer, buffer, buffer], return: i32 },
            EqualSid: { arguments: [pointer, pointer], return: i32 },
        };
        let kernel, k, n, a;
        try {
            kernel = ffi.dlopen('kernel32.dll', kernel32);
            k = kernel.functions;
            n = ffi.dlopen('ntdll.dll', ntdll).functions;
            a = ffi.dlopen('advapi32.dll', advapi32).functions;
        } catch (e) {
            return { calls: null, denied: e.code === 'ERR_ACCESS_DENIED' };
        }
        const zero = BigInt(0);
        const self = k.GetModuleHandleW(null);
        const at = self === zero ? zero : k.GetProcAddress(self, 'uv_get_osfhandle');
        if (at === zero) return { calls: null, denied: false };
        const osHandle = kernel.lib.toFunction(at, { arguments: [i32], return: pointer });

        const INVALID_HANDLE = BigInt.asUintN(64, BigInt(-1));
        const ERROR_INVALID_HANDLE = 6, ERROR_GEN_FAILURE = 31, SHARE_ALL = 7, OPEN_EXISTING = 3;
        const BACKUP_SEMANTICS = 0x2000000, OPEN_REPARSE_POINT = 0x200000;
        const DELETE = 0x10000, SYNCHRONIZE = 0x100000, READ_CONTROL = 0x20000, WRITE_DAC = 0x40000;
        const FILE_WRITE_ATTRIBUTES = 0x100, TOKEN_QUERY = 8, TOKEN_USER = 1, TOKEN_OWNER = 4;
        const SE_FILE_OBJECT = 1, OWNER_SECURITY = 1, DACL_SECURITY = 4;
        const PROTECTED_DACL = 0x80000000, UNPROTECTED_DACL = 0x20000000;
        const SE_DACL_PRESENT = 4, SE_DACL_PROTECTED = 0x1000;
        const FILE_RENAME_INFO_EX = 22, RENAME_REPLACE_IF_EXISTS = 1, RENAME_POSIX_SEMANTICS = 2;
        const SYMLINK_DIRECTORY = 1, SYMLINK_UNPRIVILEGED = 2;
        const LONGEST_PATH = 32768;

        const wide = (text) => Buffer.from(text + '\0', 'utf16le');
        const ticksOf = (ticks) => {
            const time = Buffer.alloc(8);
            time.writeBigUInt64LE(BigInt(ticks), 0);
            return time;
        };
        // Null where Windows refused, which leaves GetLastError for the caller's very next call.
        const open = (name, access, flags) => {
            const handle = k.CreateFileW(wide(name), access, SHARE_ALL, null, OPEN_EXISTING, flags, null);
            return handle === INVALID_HANDLE ? null : handle;
        };
        // A failure whose last error reads 0 would pass for success.
        const lastError = () => k.GetLastError() || ERROR_GEN_FAILURE;
        const failed = (done) => done !== 0 ? 0 : lastError();
        const statusCode = (status) => status === 0 ? 0 : n.RtlNtStatusToDosError(status);
        const wholeFile = (call) => {
            const length = Buffer.alloc(8);
            length.writeBigInt64LE(BigInt(-1), 0);
            return call(Buffer.alloc(16), Buffer.alloc(8), length);
        };
        const pointerIn = (cell) => cell.readBigUInt64LE(0);
        const tokenData = (token, type) => {
            const needed = Buffer.alloc(4);
            a.GetTokenInformation(token, type, null, 0, needed);
            const size = needed.readUInt32LE(0);
            if (size === 0) return null;
            const data = Buffer.alloc(size);
            return a.GetTokenInformation(token, type, data, size, needed) !== 0 ? data : null;
        };
        // TOKEN_USER and TOKEN_OWNER each start with the SID's pointer, into the buffer kept here for that reason.
        let sids;
        const tokenSids = () => {
            if (sids !== undefined) return sids;
            sids = null;
            const cell = Buffer.alloc(8);
            if (a.OpenProcessToken(k.GetCurrentProcess(), TOKEN_QUERY, cell) === 0) return null;
            const token = pointerIn(cell);
            const user = tokenData(token, TOKEN_USER);
            const owner = tokenData(token, TOKEN_OWNER);
            k.CloseHandle(token);
            if (user === null || owner === null) return null;
            sids = { user, owner, userSid: pointerIn(user), ownerSid: pointerIn(owner) };
            return sids;
        };
        const descriptorOf = (name, information, owner, dacl) => {
            const handle = open(name, READ_CONTROL, BACKUP_SEMANTICS);
            if (handle === null) return null;
            const descriptor = Buffer.alloc(8);
            const code = a.GetSecurityInfo(handle, SE_FILE_OBJECT, information, owner, null, dacl, null, descriptor);
            k.CloseHandle(handle);
            return code === 0 ? pointerIn(descriptor) : null;
        };
        return {
            denied: false,
            calls: {
                tryLock: (fd) => {
                    const handle = osHandle(fd);
                    if (handle === INVALID_HANDLE) return ERROR_INVALID_HANDLE;
                    return statusCode(wholeFile((status, offset, length) =>
                        n.NtLockFile(handle, null, null, null, status, offset, length, 0, 1, 1)));
                },
                unlock: (fd) => {
                    const handle = osHandle(fd);
                    if (handle === INVALID_HANDLE) return ERROR_INVALID_HANDLE;
                    return statusCode(wholeFile((status, offset, length) =>
                        n.NtUnlockFile(handle, status, offset, length, 0)));
                },
                setModifiedTime: (fd, ticks) => {
                    const handle = osHandle(fd);
                    if (handle === INVALID_HANDLE) return ERROR_INVALID_HANDLE;
                    return failed(k.SetFileTime(handle, null, null, ticksOf(ticks)));
                },
                setModifiedTimeAt: (name, ticks) => {
                    const handle = open(name, FILE_WRITE_ATTRIBUTES, BACKUP_SEMANTICS);
                    if (handle === null) return lastError();
                    const code = failed(k.SetFileTime(handle, null, null, ticksOf(ticks)));
                    k.CloseHandle(handle);
                    return code;
                },
                renamePosix: (from, to) => {
                    const handle = open(from, DELETE | SYNCHRONIZE, OPEN_REPARSE_POINT | BACKUP_SEMANTICS);
                    if (handle === null) return lastError();
                    const name = Buffer.from(to, 'utf16le');
                    const info = Buffer.alloc(20 + name.length + 2);
                    info.writeUInt32LE(RENAME_REPLACE_IF_EXISTS | RENAME_POSIX_SEMANTICS, 0);
                    info.writeUInt32LE(name.length, 16);
                    name.copy(info, 20);
                    const code = failed(k.SetFileInformationByHandle(handle, FILE_RENAME_INFO_EX, info, info.length));
                    k.CloseHandle(handle);
                    return code;
                },
                renameNoReplace: (from, to) => failed(k.MoveFileExW(wide(from), wide(to), 0)),
                makeSymlink: (link, target, folder) => {
                    const flags = SYMLINK_UNPRIVILEGED | (folder ? SYMLINK_DIRECTORY : 0);
                    return failed(k.CreateSymbolicLinkW(wide(link), wide(target), flags));
                },
                ownedByMe: (name) => {
                    const token = tokenSids();
                    if (token === null) return -1;
                    const owner = Buffer.alloc(8);
                    const descriptor = descriptorOf(name, OWNER_SECURITY, owner, null);
                    if (descriptor === null) return -1;
                    const sid = pointerIn(owner);
                    const answer = sid === zero ? -1
                        : a.EqualSid(sid, token.userSid) !== 0 || a.EqualSid(sid, token.ownerSid) !== 0 ? 1 : 0;
                    k.LocalFree(descriptor);
                    return answer;
                },
                copyDacl: (from, to) => {
                    const dacl = Buffer.alloc(8);
                    const descriptor = descriptorOf(from, DACL_SECURITY, null, dacl);
                    if (descriptor === null) return false;
                    try {
                        const control = Buffer.alloc(2);
                        if (a.GetSecurityDescriptorControl(descriptor, control, Buffer.alloc(4)) === 0) return false;
                        const bits = control.readUInt16LE(0);
                        // A NULL DACL set on the temp would grant everyone full access, so it keeps its own.
                        if ((bits & SE_DACL_PRESENT) === 0) return true;
                        const target = open(to, READ_CONTROL | WRITE_DAC, BACKUP_SEMANTICS);
                        if (target === null) return false;
                        const inheritance = (bits & SE_DACL_PROTECTED) !== 0 ? PROTECTED_DACL : UNPROTECTED_DACL;
                        const information = (DACL_SECURITY | inheritance) >>> 0;
                        const acl = pointerIn(dacl);
                        const code = a.SetSecurityInfo(target, SE_FILE_OBJECT, information, null, null, acl, null);
                        k.CloseHandle(target);
                        return code === 0;
                    } finally {
                        k.LocalFree(descriptor);
                    }
                },
                fullPath: (text) => {
                    const full = Buffer.alloc(LONGEST_PATH * 2);
                    const length = k.GetFullPathNameW(wide(text), LONGEST_PATH, full, null);
                    return length === 0 || length >= LONGEST_PATH ? null : full.toString('utf16le', 0, length * 2);
                },
            },
        };
    })()""",
)

/** The Windows calls on a Windows host with `node:ffi`, and null anywhere else, where Node's own calls are made. */
internal fun nodeWindowsHere(): WindowsCalls? = if (hostOs == HostOs.Windows) nodeWindowsOrNull else null
