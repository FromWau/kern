package com.fromwau.kern.fs.coroutines

import kotlin.test.Test
import kotlin.test.assertEquals

class InotifyTest {
    private val create = InotifyEvent.CREATE.bit

    @Test
    fun `an overflow wins over everything an event says`() = assertEquals(
        Wake.Overflow,
        wakeFor(InotifyEvent.Q_OVERFLOW.bit or create, onFolderWatch = true, hasName = true) { true },
    )

    @Test
    fun `an event on the own watch of a file is a change unless the watch ended`() = assertEquals(
        listOf(Wake.Changed, null),
        listOf(InotifyEvent.MODIFY.bit, InotifyEvent.IGNORED.bit).map {
            wakeFor(it, onFolderWatch = false, hasName = false) { false }
        },
    )

    @Test
    fun `a folder deleted moved or unmounted is gone`() = assertEquals(
        List(4) { Wake.FolderGone },
        listOf(InotifyEvent.DELETE_SELF, InotifyEvent.MOVE_SELF, InotifyEvent.IGNORED, InotifyEvent.UNMOUNT).map {
            wakeFor(it.bit, onFolderWatch = true, hasName = false) { false }
        },
    )

    @Test
    fun `a folder event names a change only for a watched name and asks a look without a name`() = assertEquals(
        listOf(Wake.Changed, null, Wake.Look),
        listOf(
            wakeFor(create, onFolderWatch = true, hasName = true) { true },
            wakeFor(create, onFolderWatch = true, hasName = true) { false },
            wakeFor(InotifyEvent.ATTRIB.bit, onFolderWatch = true, hasName = false) { false },
        ),
    )

    @Test
    fun `a batch gives its strongest wake`() = assertEquals(
        listOf(Wake.FolderGone, Wake.Overflow, Wake.Changed, Wake.Look, null),
        listOf(
            setOf(Wake.Look, Wake.FolderGone, Wake.Changed),
            setOf(Wake.Changed, Wake.Overflow),
            setOf(Wake.Look, Wake.Changed),
            setOf(Wake.Look),
            emptySet(),
        ).map(::strongest),
    )

    @Test
    fun `the masks hold the bits the kernel defines`() = assertEquals(
        listOf(0xFCE, 0x200003CE),
        listOf(FOLDER_WATCH_MASK, FILE_WATCH_MASK),
    )
}
