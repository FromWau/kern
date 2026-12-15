package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.fromSystemBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MountInfoJvmTest {
    private val mountInfo = """
        42 1 0:36 /@ / rw,noatime shared:1 - btrfs /dev/nvme1n1p2 rw,subvol=/@
        45 42 0:27 / /sys rw,nosuid,nodev,noexec,relatime shared:5 - sysfs sysfs rw
        46 42 0:26 / /proc rw,nosuid,nodev,noexec,relatime shared:12 - proc proc rw
        47 45 0:30 / /sys/fs/cgroup rw,nosuid,nodev,noexec,relatime shared:6 - cgroup2 cgroup2 rw
        48 46 0:31 / /proc/sys/fs/binfmt_misc rw,relatime shared:13 - autofs systemd-1 rw
        60 42 0:40 / /home rw,relatime shared:20 - ext4 /dev/sda1 rw
        61 60 0:41 / /home/me/my\040disk rw,relatime - vfat /dev/sdb1 rw
        62 60 0:42 / /home/me/tab\011and\134slash rw,relatime - xfs /dev/sdc1 rw
        63 60 0:43 / /home/me/stack rw,relatime - ext4 /dev/sdd1 rw
        64 63 0:44 / /home/me/stack rw,relatime - tmpfs tmpfs rw
        not a mount line
    """.trimIndent().encodeToByteArray()

    @Test
    fun `a path under proc is on proc`() {
        assertEquals("proc", mountedTypeAt(mountInfo, Path("/proc/meminfo")))
        assertEquals("proc", mountedTypeAt(mountInfo, Path("/proc")))
    }

    @Test
    fun `a path under sys is on sysfs`() {
        assertEquals("sysfs", mountedTypeAt(mountInfo, Path("/sys/kernel/uevent_seqnum")))
    }

    @Test
    fun `the longest mount point holding the path decides`() {
        assertEquals("cgroup2", mountedTypeAt(mountInfo, Path("/sys/fs/cgroup/cgroup.events")))
        assertEquals("autofs", mountedTypeAt(mountInfo, Path("/proc/sys/fs/binfmt_misc/status")))
        assertEquals("ext4", mountedTypeAt(mountInfo, Path("/home/me/notes.txt")))
    }

    @Test
    fun `a mount point is matched by whole names only`() {
        assertEquals("btrfs", mountedTypeAt(mountInfo, Path("/processes/x")))
        assertEquals("ext4", mountedTypeAt(mountInfo, Path("/home/me/my disk2/x")))
    }

    @Test
    fun `octal escapes in a mount point are read as the characters they stand for`() {
        assertEquals("vfat", mountedTypeAt(mountInfo, Path("/home/me/my disk/photo.jpg")))
        assertEquals("xfs", mountedTypeAt(mountInfo, Path("/home/me/tab\tand\\slash/x")))
    }

    @Test
    fun `a later mount on the same point hides the earlier one`() {
        assertEquals("tmpfs", mountedTypeAt(mountInfo, Path("/home/me/stack/x")))
    }

    @Test
    fun `a table without a mount holding the path has no type`() {
        assertNull(mountedTypeAt("".encodeToByteArray(), Path("/proc/meminfo")))
        assertNull(mountedTypeAt("not a mount line".encodeToByteArray(), Path("/proc/meminfo")))
    }

    @Test
    fun `a mount point not in UTF-8 is matched by its bytes`() {
        val cafE9 = "/mnt/caf".encodeToByteArray() + 0xE9.toByte()
        val cafE8 = "/mnt/caf".encodeToByteArray() + 0xE8.toByte()
        val table = "70 60 0:45 / ".encodeToByteArray() + cafE9 + " rw - vfat /dev/sde1 rw\n".encodeToByteArray() +
            "71 60 0:46 / ".encodeToByteArray() + cafE8 + " rw - xfs /dev/sdf1 rw".encodeToByteArray()

        assertEquals("vfat", mountedTypeAt(table, Path(OsString.fromSystemBytes(cafE9)) / "x"))
    }
}
