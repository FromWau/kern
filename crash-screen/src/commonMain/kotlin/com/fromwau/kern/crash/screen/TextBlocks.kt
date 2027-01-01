package com.fromwau.kern.crash.screen

import com.fromwau.kern.text.takeWhole

/**
 * This text in blocks small enough to lay out one at a time. Shown below each other they read as the whole text. A
 * line too long for a block is cut, never inside a surrogate pair.
 */
internal fun String.textBlocks(): List<String> = buildList {
    val block = StringBuilder()
    var lines = 0
    this@textBlocks.removeSuffix("\n").lineSequence().flatMap { it.pieces() }.forEach { piece ->
        if (lines == MAX_BLOCK_LINES || (lines > 0 && block.length + piece.length >= MAX_BLOCK_CHARS)) {
            add(block.toString())
            block.clear()
            lines = 0
        }
        if (lines > 0) block.append('\n')
        block.append(piece)
        lines++
    }
    add(block.toString())
}

private fun String.pieces(): List<String> {
    val pieces = mutableListOf<String>()
    var start = 0
    while (length - start > MAX_BLOCK_CHARS) {
        val piece = substring(start, start + MAX_BLOCK_CHARS).takeWhole(MAX_BLOCK_CHARS)
        pieces += piece
        start += piece.length
    }
    pieces += substring(start)
    return pieces
}

internal const val MAX_BLOCK_LINES = 40
internal const val MAX_BLOCK_CHARS = 4_000
