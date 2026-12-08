package com.fromwau.kern.exec

/**
 * Runs [block] with this process's `environ` set to what [change] makes of its entries, which may hold entries
 * `setenv` refuses, then puts the old one back. [block] gets the entries set.
 */
expect fun <T> withEnviron(
    change: (List<ByteArray>) -> List<ByteArray>,
    block: (List<ByteArray>) -> T,
): T
