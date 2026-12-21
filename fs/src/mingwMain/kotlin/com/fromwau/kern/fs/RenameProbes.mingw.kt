package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import platform.windows.BY_HANDLE_FILE_INFORMATION
import platform.windows.ERROR_INSUFFICIENT_BUFFER
import platform.windows.EqualSid
import platform.windows.FILE_FLAG_BACKUP_SEMANTICS
import platform.windows.GENERIC_WRITE
import platform.windows.GetCurrentProcess
import platform.windows.GetSecurityDescriptorOwner
import platform.windows.HANDLE
import platform.windows.HANDLEVar
import platform.windows.OPEN_EXISTING
import platform.windows.OWNER_SECURITY_INFORMATION
import platform.windows.OpenProcessToken
import platform.windows.PSIDVar
import platform.windows.READ_CONTROL
import platform.windows.TOKEN_OWNER
import platform.windows.TOKEN_QUERY
import platform.windows.TOKEN_USER
import platform.windows.TokenOwner
import platform.windows.TokenUser
import platform.windows.WINBOOLVar
import com.fromwau.kern.fs.win32.kern_fs_CloseHandle as CloseHandle
import com.fromwau.kern.fs.win32.kern_fs_FlushFileBuffers as FlushFileBuffers
import com.fromwau.kern.fs.win32.kern_fs_GetFileInformationByHandle as GetFileInformationByHandle
import com.fromwau.kern.fs.win32.kern_fs_GetKernelObjectSecurity as GetKernelObjectSecurity
import com.fromwau.kern.fs.win32.kern_fs_GetTokenInformation as GetTokenInformation

@OptIn(ExperimentalForeignApi::class)
internal actual fun fileIdentity(path: Path): FileIdentity? {
    // Reading attributes and the owner needs no read access, so a file this process may not read still answers.
    val handle = openExisting(path, access = READ_CONTROL.convert()) ?: return null
    try {
        val links = memScoped {
            val info = alloc<BY_HANDLE_FILE_INFORMATION>()
            if (GetFileInformationByHandle(handle, info.ptr) != 0) info.nNumberOfLinks.toLong() else null
        } ?: return null
        return FileIdentity(linkCount = links, ownedByCurrentUser = ownedByCurrentUser(handle))
    } finally {
        CloseHandle(handle)
    }
}

/**
 * Whether the owner of the file open at [handle] is this process's, as [ownedByToken] decides, or null when either
 * cannot be read.
 */
@OptIn(ExperimentalForeignApi::class)
private fun ownedByCurrentUser(handle: HANDLE): Boolean? = memScoped {
    val token = alloc<HANDLEVar>()
    if (OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY.convert(), token.ptr) == 0) return@memScoped null
    try {
        val user = securityData { buffer, size, needed ->
            GetTokenInformation(token.value, TokenUser, buffer, size, needed)
        } ?: return@memScoped null
        val defaultOwner = securityData { buffer, size, needed ->
            GetTokenInformation(token.value, TokenOwner, buffer, size, needed)
        } ?: return@memScoped null
        val descriptor = securityData { buffer, size, needed ->
            GetKernelObjectSecurity(handle, OWNER_SECURITY_INFORMATION.convert(), buffer, size, needed)
        } ?: return@memScoped null
        val owner = alloc<PSIDVar>()
        val defaulted = alloc<WINBOOLVar>()
        if (GetSecurityDescriptorOwner(descriptor, owner.ptr, defaulted.ptr) == 0) return@memScoped null
        val ownerSid = owner.value ?: return@memScoped null
        ownedByToken(
            owner = ownerSid,
            user = user.reinterpret<TOKEN_USER>().pointed.User.Sid,
            defaultOwner = defaultOwner.reinterpret<TOKEN_OWNER>().pointed.Owner,
        ) { a, b -> a != null && b != null && EqualSid(a, b) != 0 }
    } finally {
        CloseHandle(token.value)
    }
}

/**
 * The bytes a Windows call that fills a caller's buffer gives, asked twice: once for the size it needs, then into a
 * buffer of that size. Null when it fails for any other reason.
 */
@OptIn(ExperimentalForeignApi::class)
private fun MemScope.securityData(fill: (CPointer<ByteVar>?, UInt, CPointer<UIntVar>) -> Int): CPointer<ByteVar>? {
    val needed = alloc<UIntVar>()
    if (fill(null, 0u, needed.ptr) == 0 && lastWindowsError() != ERROR_INSUFFICIENT_BUFFER.convert<UInt>()) return null
    val buffer = allocArray<ByteVar>(needed.value.toInt())
    return buffer.takeIf { fill(it, needed.value, needed.ptr) != 0 }
}

@OptIn(ExperimentalForeignApi::class)
internal fun syncFile(path: Path): Exception? {
    val handle = openExisting(path, access = GENERIC_WRITE.convert()) ?: return windowsFailure(lastWindowsError(), path)
    val failure = if (FlushFileBuffers(handle) != 0) null else windowsFailure(lastWindowsError(), path)
    CloseHandle(handle)
    return failure
}

// Windows has no call that syncs a directory's entries.
internal actual fun syncDirectory(directory: Path): Exception? = null

// kern renames here with MoveFileExW and MOVEFILE_REPLACE_EXISTING, the call the JVM's ATOMIC_MOVE makes on Windows.
// Windows documents that it replaces the file, not that it does so in one step.
internal actual val renameReplacesAtomically: Boolean = true

/**
 * Opens the file or folder at [path], following links, with [access]; null when it cannot be opened, with the reason
 * in [lastWindowsError]. Without backup semantics Windows opens no folder.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun openExisting(
    path: Path,
    access: UInt,
): HANDLE? = openHandle(path, access, OPEN_EXISTING, FILE_FLAG_BACKUP_SEMANTICS.convert())

// Windows has no extended attributes of this kind, and Auto does not rename an existing file there.
internal actual fun copyAttributes(
    from: Path,
    to: Path,
): Boolean = true
