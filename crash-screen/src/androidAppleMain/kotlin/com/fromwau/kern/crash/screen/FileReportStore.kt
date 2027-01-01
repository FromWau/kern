package com.fromwau.kern.crash.screen

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.WriteMode
import com.fromwau.kern.fs.delete
import com.fromwau.kern.fs.readText
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result

/** Keeps the report as `crash.json` in [folder], which a save makes where it is missing. By `kern:fs`. */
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
