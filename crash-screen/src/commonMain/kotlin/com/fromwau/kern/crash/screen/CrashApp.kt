package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.AppId

/**
 * What an app says about itself for its crash reports.
 *
 * ```kotlin
 * CrashApp(AppId("com", "fromwau", "echo"), ownPackage = "com.fromwau.echo")
 * ```
 *
 * @property id the app's identity, which names the folder a report is saved in.
 * @property ownPackage the package all of the app's own code is under, so a report can name the frame of the trace to
 *   start reading at.
 * @property name what a report calls the app.
 * @property recentLog the sink that keeps the last log lines for a report; add it to your logger's config too. Null for
 *   a report without log lines.
 * @property showLog false leaves the log lines out of every report, for an app whose log its users should not see.
 */
public class CrashApp(
    public val id: AppId,
    public val ownPackage: String,
    public val name: String = id.application,
    public val recentLog: RecentLog? = null,
    public val showLog: Boolean = true,
) {
    /** Made with the app, as a crash may leave no memory to make it, nor to load the code that records one. */
    internal val bareCrash: RecordedCrash = bareCrashOf(name)
}
