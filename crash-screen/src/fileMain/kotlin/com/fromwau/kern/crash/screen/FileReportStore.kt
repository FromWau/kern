package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.WriteMode
import com.fromwau.kern.fs.delete
import com.fromwau.kern.fs.readText
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.map
import com.fromwau.kern.result.mapError

/** Keeps the report as `crash.json` in [folder], which a save makes where it is missing. */
internal class FileReportStore(folder: Path) : ReportStore {
    private val file = folder / "crash.json"

    // By rename, so a process killed during the save leaves the report before, and never half of one.
    override fun save(report: CrashReport): Boolean = withoutInterrupt {
        file.writeText(report.toSavedText(), WriteMode.Replace, ownerOnly = true) is Result.Success
    }

    override fun load(): CrashReport? {
        val report = when (val read = file.readText(maxBytes = MAX_SAVED_BYTES.toLong())) {
            is Result.Success -> savedReportOrNull(read.value)
            // Another failure may pass, and a folder or device in the file's place is not ours to delete.
            is Result.Error -> if (read.error is FileError.TooLarge) null else return null
        }
        if (report == null) clear()
        return report
    }

    override fun clear() {
        val _ = file.delete()
    }
}

/** The folder of this app's state under [dirs], where its report is saved. */
internal fun CrashApp.stateFolder(dirs: BaseDirs): Result<Path, CrashScreenError> =
    dirs.forApp(id).map { it.state }.mapError { CrashScreenError.NoFolder(it) }

/**
 * Runs [block] with this thread's interrupt put aside and set again after. A thread may crash interrupted, and
 * Android's file channels refuse to write on such a thread.
 */
internal expect inline fun <T> withoutInterrupt(block: () -> T): T
