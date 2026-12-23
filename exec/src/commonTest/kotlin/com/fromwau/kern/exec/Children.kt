package com.fromwau.kern.exec

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import kotlin.time.Duration
import kotlin.time.TimeSource

/** Starts this command and returns every event its child reports, failing the test when it does not start. */
fun Command.events(): List<ChildEvent> = SystemStarter.start(this).assertSuccess().drain()

/** Takes events until the child has none left. */
@IgnorableReturnValue
fun Child.drain(): List<ChildEvent> = generateSequence { next() }.toList()

/** Everything written to [stream], joined. */
fun List<ChildEvent>.text(stream: ChildStream): String =
    filterIsInstance<ChildEvent.Output>().filter { it.stream == stream }.joinToString("") { it.text }

/** `/bin/sh -c script sh args...`: the script sees [args] as `$1`, `$2` and on. */
fun sh(script: String, vararg args: String) = Command(listOf("/bin/sh", "-c", script, "sh") + args)

/** A new empty folder, made by `mktemp -d`, without symbolic links in its path so `pwd -P` gives it back. */
fun temporaryFolder(): Path = Path(sh("cd \"$(mktemp -d)\" && pwd -P").events().text(ChildStream.Stdout).trim())

/** Runs [test] with a new empty folder, removed afterwards. */
fun withFolder(test: (Path) -> Unit) {
    val folder = temporaryFolder()
    try {
        test(folder)
    } finally {
        folder.removeAll()
    }
}

/** Removes this folder and everything in it. */
fun Path.removeAll() {
    val events = sh("rm -rf \"$1\"", toString()).events()
    check(ChildEvent.Exited(0) in events) { "removing $this: $events" }
}

/** Whether these tests run as root, who may enter and read any folder whatever its mode says. */
val runsAsRoot: Boolean by lazy { sh("id -u").events().text(ChildStream.Stdout).trim() == "0" }

/** The value a test gives `KERN_RAW` before [rawVariableCheck]: `a`, the byte 0xFF, `b`, which is not UTF-8. */
val rawVariableBytes: ByteArray = byteArrayOf('a'.code.toByte(), 0xFF.toByte(), 'b'.code.toByte())

/** Prints `same` when the child started with [environment] sees `KERN_RAW` as [rawVariableBytes], else `changed`. */
fun rawVariableCheck(environment: Environment): String = Command(
    listOf("/bin/sh", "-c", "if [ \"\$KERN_RAW\" = \"\$(printf 'a\\377b')\" ]; then echo same; else echo changed; fi"),
    environment = environment,
).events().text(ChildStream.Stdout).trim()

/**
 * Prints how many of `KERN_<0xFF>=1` and `KERN_<0xFE>=2`, two names that are not UTF-8, the child started with
 * [environment] sees byte for byte. grep reads its own environment: a shell would drop such names before it ran.
 */
fun rawNamesCheck(environment: Environment): String = Command(
    listOf("/usr/bin/env", "LC_ALL=C", "grep", "-zcaP", "^KERN_\\xff=1$|^KERN_\\xfe=2$", "/proc/self/environ"),
    environment = environment,
).events().text(ChildStream.Stdout).trim()

/** The environments that pass this process's variables on. */
val inheritingEnvironments: List<Environment> =
    listOf(Environment.Inherit, Environment.InheritWith(set = mapOf("KERN_OTHER" to "1")))

/** Whether [condition] holds within [timeout], checked every 50 ms. */
fun eventually(timeout: Duration, condition: () -> Boolean): Boolean {
    val started = TimeSource.Monotonic.markNow()
    while (!condition()) {
        if (started.elapsedNow() > timeout) return false
        val _ = sh("sleep 0.05").events()
    }
    return true
}

/** The pids of the running `sleep`s in process group [group], one per line; empty when there are none. */
fun sleepsIn(group: Int): String =
    Command(listOf("pgrep", "-g", group.toString(), "-f", SLEEP)).events().text(ChildStream.Stdout)

/** Ends the `sleep`s in process group [group]. */
fun killSleepsIn(group: Int) {
    val _ = Command(listOf("pkill", "-g", group.toString(), "-f", SLEEP)).events()
}

// By command line, which a zombie no longer has: a dead sleep not yet reaped keeps its name.
private const val SLEEP = "^sleep "
