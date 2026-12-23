package com.fromwau.kern.logger.file

/**
 * Loads what a [FileSink] needs to write, roll and reopen, once per process, while there is memory: a class that first
 * loads on a full heap can stay broken for good, and every write with it. Never throws, and touches no file of the
 * user's.
 */
internal expect fun loadFileSink()
