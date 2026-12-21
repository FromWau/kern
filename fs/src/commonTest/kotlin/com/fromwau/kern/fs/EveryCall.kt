package com.fromwau.kern.fs

import com.fromwau.kern.dirs.AppDirs
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import kotlin.test.fail

/**
 * Every public fs call that answers a [Result], made on [path] and [other], by name with its answer: what a runtime
 * that refuses every file call, such as a browser or WASI with no folder pre-opened, must answer
 * [FileError.Unsupported] to. A [Reader], [Writer], [ReadFile] or [AppendFile] is only had through one of these, so
 * their own calls are not listed.
 */
internal fun everyResultCall(
    path: Path,
    other: Path,
): Map<String, () -> Result<*, *>> {
    val dirs = AppDirs(config = path, data = path, state = path, cache = path, temp = path)
    val never = { fail("a block ran where no file call works") }
    return mapOf(
        "readText" to { path.readText() },
        "readBytes" to { path.readBytes() },
        "readPrefix" to { path.readPrefix(maxBytes = 1) },
        "openRead" to { path.openRead() },
        "fileType" to { path.fileType() },
        "fileType without following links" to { path.fileType(followLinks = false) },
        "fileSize" to { path.fileSize() },
        "modifiedAt" to { path.modifiedAt() },
        "list" to { path.list() },
        "info" to { path.info() },
        "stamp" to { path.stamp() },
        "permissions" to { path.permissions() },
        "mayExecute" to { path.mayExecute() },
        "reader" to { path.reader() },
        "privateReader" to { path.privateReader() },
        "writer" to { path.writer() },
        "privateWriter" to { path.privateWriter() },
        "writeText" to { path.writeText("a") },
        "writeBytes" to { path.writeBytes(byteArrayOf(1)) },
        "writeStreamed" to { path.writeStreamed { never() } },
        "copyTo" to { path.copyTo(other) },
        "moveTo" to { path.moveTo(other) },
        "delete" to { path.delete() },
        "deleteRecursively" to { path.deleteRecursively() },
        "createDirectories" to { path.createDirectories() },
        "createDirectoryAtomically" to { path.createDirectoryAtomically { never() } },
        "walkTopDown" to { path.walkTopDown() },
        "openAppend" to { path.openAppend() },
        "isSymlink" to { path.isSymlink() },
        "readSymlink" to { path.readSymlink() },
        "createSymlink" to { path.createSymlink(other) },
        "switchSymlinkTo" to { path.switchSymlinkTo(other) },
        "realPath" to { path.realPath() },
        "canonicalPath" to { path.canonicalPath() },
        "instanceName" to { path.instanceName() },
        "tryLock" to { path.tryLock() },
        "withLock" to { path.withLock { never() } },
        "leftovers" to { path.leftovers() },
        "leftoversIn" to { path.leftoversIn() },
        "AppDirs leftovers" to { dirs.leftovers() },
        "singleInstance" to { dirs.singleInstance("app") },
        "singleInstanceAttempt" to { dirs.singleInstanceAttempt("app") },
        "singleInstance by key" to { dirs.singleInstance(path) },
        "withRunTemp" to { dirs.withRunTemp { never() } },
        "staleTempRuns" to { dirs.staleTempRuns() },
        "clearStaleTempRuns" to { dirs.clearStaleTempRuns() },
    )
}

/** The fs calls with no error channel that look at files, made on [path], by name. */
internal fun everyPlainCall(path: Path): Map<String, () -> Any?> = mapOf(
    "exists" to { path.exists() },
    "alreadyExists" to { path.alreadyExists() },
    "linkChain" to { path.linkChain() },
    "linksOnTheWay" to { path.linksOnTheWay() },
    "fileKeyOrNull" to { fileKeyOrNull(path) },
    "currentProcessIdOrNull" to { currentProcessIdOrNull() },
)

/** What each of [calls] answered, or what it threw, by name. */
internal fun answersOf(calls: Map<String, () -> Any?>): Map<String, Any?> = calls.mapValues { (val call = value) ->
    try {
        call()
    } catch (e: Throwable) {
        "threw $e"
    }
}

/** The names of the [answers] that are anything but [FileError.Unsupported] for [why], with what they were. */
internal fun notUnsupported(
    answers: Map<String, Any?>,
    why: NativeUnavailable,
): Map<String, Any?> = answers.filterValues { answer ->
    val error = (answer as? Result.Error<*>)?.error
    error !is FileError.Unsupported || error.why != why
}

/** What [everyPlainCall] answers for [path] where no file can be looked up. */
internal fun plainAnswersWithoutFiles(path: Path): Map<String, Any?> = mapOf(
    "exists" to false,
    "alreadyExists" to FileError.AlreadyExists(path, FileType.Other),
    "linkChain" to listOf(path),
    "linksOnTheWay" to emptyList<Path>(),
    "fileKeyOrNull" to null,
    "currentProcessIdOrNull" to null,
)
