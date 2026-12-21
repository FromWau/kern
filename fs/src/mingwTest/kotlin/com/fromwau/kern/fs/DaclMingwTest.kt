package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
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
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.value
import platform.windows.DACL_SECURITY_INFORMATION
import platform.windows.GetSecurityDescriptorControl
import platform.windows.GetSecurityDescriptorDacl
import platform.windows.HANDLE
import platform.windows.PACL
import platform.windows.PACLVar
import platform.windows.PROTECTED_DACL_SECURITY_INFORMATION
import platform.windows.READ_CONTROL
import platform.windows.SE_DACL_PROTECTED
import platform.windows.WINBOOLVar
import platform.windows.WRITE_DAC
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import com.fromwau.kern.fs.win32.kern_fs_CloseHandle as CloseHandle
import com.fromwau.kern.fs.win32.kern_fs_GetKernelObjectSecurity as GetKernelObjectSecurity
import com.fromwau.kern.fs.win32.kern_fs_SetFileDacl as SetFileDacl

@OptIn(ExperimentalForeignApi::class)
class DaclMingwTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a write by rename keeps the protected DACL of the file it replaces`() {
        val file = dir / "settings.toml"
        file.writeRaw("a = 1")
        protectDacl(file)
        val before = daclOf(file)

        val written = file.writeText("a = 2", WriteMode.Atomic).assertSuccess()

        assertEquals(WriteWay.Renamed, written.way)
        val after = daclOf(file)
        assertTrue(after.protected)
        assertContentEquals(before.entries, after.entries)
    }

    private class Dacl(
        val protected: Boolean,
        val entries: ByteArray,
    )

    private fun daclOf(path: Path): Dacl = withHandle(path, READ_CONTROL.convert()) { handle ->
        memScoped {
            val descriptor = daclDescriptor(handle)
            val control = alloc<UShortVar>()
            val revision = alloc<UIntVar>()
            check(GetSecurityDescriptorControl(descriptor, control.ptr, revision.ptr) != 0)
            val acl = assertNotNull(daclIn(descriptor), "$path has a null DACL")
            Dacl(
                protected = control.value.toInt() and SE_DACL_PROTECTED != 0,
                entries = acl.readBytes(acl.pointed.AclSize.toInt()),
            )
        }
    }

    // Protecting the DACL turns the ACEs the file inherited from its folder into its own.
    private fun protectDacl(path: Path) = withHandle(path, (READ_CONTROL or WRITE_DAC).convert()) { handle ->
        memScoped {
            val dacl = daclIn(daclDescriptor(handle))
            val information = DACL_SECURITY_INFORMATION.convert<UInt>() or PROTECTED_DACL_SECURITY_INFORMATION.convert()
            check(SetFileDacl(handle, information, dacl) == 0u) { "protecting the DACL of $path failed" }
        }
    }

    private fun MemScope.daclDescriptor(handle: HANDLE): CPointer<ByteVar> {
        val information = DACL_SECURITY_INFORMATION.convert<UInt>()
        val needed = alloc<UIntVar>()
        GetKernelObjectSecurity(handle, information, null, 0u, needed.ptr)
        val descriptor = allocArray<ByteVar>(needed.value.toInt())
        check(GetKernelObjectSecurity(handle, information, descriptor, needed.value, needed.ptr) != 0)
        return descriptor
    }

    private fun MemScope.daclIn(descriptor: CPointer<ByteVar>): PACL? {
        val present = alloc<WINBOOLVar>()
        val dacl = alloc<PACLVar>()
        val defaulted = alloc<WINBOOLVar>()
        check(GetSecurityDescriptorDacl(descriptor, present.ptr, dacl.ptr, defaulted.ptr) != 0)
        return dacl.value
    }

    private fun <T> withHandle(
        path: Path,
        access: UInt,
        use: (HANDLE) -> T,
    ): T {
        val handle = checkNotNull(openExisting(path, access)) { "$path did not open: error ${lastWindowsError()}" }
        try {
            return use(handle)
        } finally {
            CloseHandle(handle)
        }
    }
}
