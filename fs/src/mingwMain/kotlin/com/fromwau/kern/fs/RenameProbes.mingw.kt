package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.UShortVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import platform.windows.BY_HANDLE_FILE_INFORMATION
import platform.windows.DACL_SECURITY_INFORMATION
import platform.windows.ERROR_INSUFFICIENT_BUFFER
import platform.windows.ERROR_SUCCESS
import platform.windows.EqualSid
import platform.windows.FILE_FLAG_BACKUP_SEMANTICS
import platform.windows.GetCurrentProcess
import platform.windows.GetSecurityDescriptorControl
import platform.windows.GetSecurityDescriptorDacl
import platform.windows.GetSecurityDescriptorOwner
import platform.windows.HANDLE
import platform.windows.HANDLEVar
import platform.windows.OPEN_EXISTING
import platform.windows.OWNER_SECURITY_INFORMATION
import platform.windows.OpenProcessToken
import platform.windows.PACLVar
import platform.windows.PROTECTED_DACL_SECURITY_INFORMATION
import platform.windows.PSIDVar
import platform.windows.READ_CONTROL
import platform.windows.SE_DACL_PROTECTED
import platform.windows.TOKEN_OWNER
import platform.windows.TOKEN_QUERY
import platform.windows.TOKEN_USER
import platform.windows.TokenOwner
import platform.windows.TokenUser
import platform.windows.UNPROTECTED_DACL_SECURITY_INFORMATION
import platform.windows.WINBOOLVar
import platform.windows.WRITE_DAC
import com.fromwau.kern.fs.win32.kern_fs_CloseHandle as CloseHandle
import com.fromwau.kern.fs.win32.kern_fs_GetFileInformationByHandle as GetFileInformationByHandle
import com.fromwau.kern.fs.win32.kern_fs_GetKernelObjectSecurity as GetKernelObjectSecurity
import com.fromwau.kern.fs.win32.kern_fs_GetTokenInformation as GetTokenInformation
import com.fromwau.kern.fs.win32.kern_fs_SetFileDacl as SetFileDacl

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

/**
 * Gives [to] the DACL of [from], protected from inheritance where that one is, so a file replaced by a renamed temp
 * keeps who may use it. Windows has no extended attributes of this kind.
 */
@OptIn(ExperimentalForeignApi::class)
internal actual fun copyAttributes(
    from: Path,
    to: Path,
): Boolean {
    val source = openExisting(from, READ_CONTROL.convert()) ?: return false
    try {
        val target = openExisting(to, (READ_CONTROL or WRITE_DAC).convert()) ?: return false
        try {
            return copyDacl(source, target)
        } finally {
            CloseHandle(target)
        }
    } finally {
        CloseHandle(source)
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun copyDacl(
    from: HANDLE,
    to: HANDLE,
): Boolean = memScoped {
    val descriptor = securityData { buffer, size, needed ->
        GetKernelObjectSecurity(from, DACL_SECURITY_INFORMATION.convert(), buffer, size, needed)
    } ?: return@memScoped false
    val control = alloc<UShortVar>()
    val revision = alloc<UIntVar>()
    if (GetSecurityDescriptorControl(descriptor, control.ptr, revision.ptr) == 0) return@memScoped false
    val present = alloc<WINBOOLVar>()
    val dacl = alloc<PACLVar>()
    val defaulted = alloc<WINBOOLVar>()
    if (GetSecurityDescriptorDacl(descriptor, present.ptr, dacl.ptr, defaulted.ptr) == 0) return@memScoped false
    // A NULL DACL set on the temp would grant everyone full access, so it keeps the one it inherited.
    if (present.value == 0) return@memScoped true
    val inheritance = if (control.value.toInt() and SE_DACL_PROTECTED != 0) {
        PROTECTED_DACL_SECURITY_INFORMATION.convert<UInt>()
    } else {
        UNPROTECTED_DACL_SECURITY_INFORMATION.convert()
    }
    val information = DACL_SECURITY_INFORMATION.convert<UInt>() or inheritance
    SetFileDacl(to, information, dacl.value) == ERROR_SUCCESS.toUInt()
}
