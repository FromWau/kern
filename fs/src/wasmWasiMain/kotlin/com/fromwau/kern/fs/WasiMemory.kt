@file:OptIn(UnsafeWasmMemoryApi::class, ExperimentalWasmInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import kotlin.wasm.ExperimentalWasmInterop
import kotlin.wasm.unsafe.MemoryAllocator
import kotlin.wasm.unsafe.Pointer
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi

/** A string as preview1 takes one: [length] bytes at [address], with no NUL after them. */
internal class WasiString(val address: Int, val length: Int)

/** The units of [name] in memory this allocator hands out, valid until its scope ends. */
internal fun MemoryAllocator.units(name: OsString): WasiString {
    val bytes = name.encodedBytes()
    // One byte at least, as an empty string still needs an address.
    val start = allocate(maxOf(bytes.size, 1))
    bytes.forEachIndexed { index, byte -> (start + index).storeByte(byte) }
    return WasiString(start.address.toInt(), bytes.size)
}

/** The [length] bytes from this pointer on. */
internal fun Pointer.bytes(length: Int): ByteArray = ByteArray(length) { (this + it).loadByte() }

/** The bytes of a preview1 `iovec` or `ciovec`: a pointer and a length, 4 bytes each. */
internal const val IOVEC_SIZE = 8

/** The bytes of a preview1 `filestat`. */
internal const val FILESTAT_SIZE = 64

/** The preview1 `filestat` at this pointer. */
internal fun Pointer.filestat(): WasiStat = WasiStat(
    dev = loadLong(),
    ino = (this + 8).loadLong(),
    filetype = (this + 16).loadByte().toInt() and 0xFF,
    nlink = (this + 24).loadLong(),
    size = (this + 32).loadLong(),
    atim = (this + 40).loadLong(),
    mtim = (this + 48).loadLong(),
    ctim = (this + 56).loadLong(),
)

/** The bytes of a preview1 `dirent`, which `fd_readdir` follows with the entry's name. */
internal const val DIRENT_SIZE = 24

/**
 * One entry `fd_readdir` wrote: [next], the cookie to read on from after it, its inode [ino], the [nameLength] bytes of
 * the name that follow it, and its [filetype] as [WasiFileType] numbers it.
 */
internal class WasiDirent(
    val next: Long,
    val ino: Long,
    val nameLength: Int,
    val filetype: Int,
)

/** The preview1 `dirent` at this pointer. */
internal fun Pointer.dirent(): WasiDirent = WasiDirent(
    next = loadLong(),
    ino = (this + 8).loadLong(),
    nameLength = (this + 16).loadInt(),
    filetype = (this + 20).loadByte().toInt() and 0xFF,
)
