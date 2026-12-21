import org.gradle.api.Action
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.Task
import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption

private const val DRIVER_CALL = "new WASI("
private const val DRIVER_MARKER = "env, });"
private const val DRIVER_REWRITE = "env: { ...env, TMPDIR: '/tmp' }, preopens: { '/tmp': %s } });"

/**
 * Makes the WASI tests of this module run with `/tmp` pre-opened onto `<build>/wasi-root` and `TMPDIR` set to `/tmp`,
 * on Node.js and on wasmtime: Kotlin's generated Node driver gives `new WASI(...)` no preopens, and its wasmtime runner
 * passes no `--dir`. Node's `/tmp` is `<build>/wasi-node-root` instead, removed after its run, since Node's WASI on
 * Windows cannot list a folder for the tests to clear. wasmtime also pre-opens `/unlistable` onto
 * `<build>/wasi-unlistable`, a folder holding a name not in UTF-8, and `/unlistable-below` onto
 * `<build>/wasi-unlistable-below`, whose `sub` holds one.
 */
fun Project.wasiTestPreopen() {
    val root = layout.buildDirectory.dir("wasi-root").get().asFile
    val nodeRoot = layout.buildDirectory.dir("wasi-node-root").get().asFile
    val unlistable = layout.buildDirectory.dir("wasi-unlistable").get().asFile
    val unlistableBelow = layout.buildDirectory.dir("wasi-unlistable-below").get().asFile
    val drivers = layout.buildDirectory.dir("compileSync/wasmWasi/test/testDevelopmentExecutable/kotlin").get().asFile
    // A finalizer, since a failed test run skips a doLast; a root of its own, so wasmtime's run beside it keeps its.
    val removeNodeRoot = tasks.register("removeWasiNodeRoot") { doLast(RemoveTreeAction(nodeRoot)) }
    tasks.withType(KotlinJsTest::class.java).matching { it.name == "wasmWasiNodeTest" }.configureEach {
        doFirst(PreopenDriverAction(nodeRoot, drivers))
        finalizedBy(removeNodeRoot)
    }
    tasks.withType(KotlinJsTest::class.java).matching { it.name == "wasmWasiWasmtimeTest" }.configureEach {
        doFirst(MakeFolderAction(root))
        doFirst(MakeUnlistableFolderAction(unlistable))
        doFirst(MakeUnlistableFolderAction(unlistableBelow.resolve("sub")))
        doLast(RemoveTreeAction(unlistable))
        doLast(RemoveTreeAction(unlistableBelow))
        wasmtimeArgs.addAll("--dir", "${root.absolutePath}::/tmp")
        wasmtimeArgs.addAll("--dir", "${unlistable.absolutePath}::/unlistable")
        wasmtimeArgs.addAll("--dir", "${unlistableBelow.absolutePath}::/unlistable-below")
        // Not `--env`: wasmtime lists the inherited variables first, and kern takes a name's first value.
        environment("TMPDIR", "/tmp")
    }
    // A failed test run skips the doLast, and Gradle's own delete cannot find a name not in UTF-8 again.
    tasks.matching { it.name == "clean" }.configureEach {
        doFirst(RemoveTreeAction(unlistable))
        doFirst(RemoveTreeAction(unlistableBelow))
    }
}

private class MakeFolderAction(private val folder: File) : Action<Task> {
    override fun execute(task: Task) {
        folder.mkdirs()
    }
}

/**
 * Writes `ok.txt` and `caf\xE9.txt` into [folder], since a guest on wasmtime cannot make a name not in UTF-8; only
 * `ok.txt` on macOS, whose APFS refuses the other, and on Windows, whose UTF-16 names would hold U+FFFD for the byte.
 */
private class MakeUnlistableFolderAction(private val folder: File) : Action<Task> {
    override fun execute(task: Task) {
        folder.mkdirs()
        folder.resolve("ok.txt").writeText("ok")
        val os = System.getProperty("os.name")
        if (os.startsWith("Mac") || os.startsWith("Windows")) return
        // A file URI carries the byte E9 as is; a java.io name would be encoded from UTF-16 instead.
        val folderUri = folder.toPath().toUri().toASCIIString().trimEnd('/')
        Files.write(java.nio.file.Path.of(URI("$folderUri/caf%E9.txt")), ByteArray(0))
    }
}

/** Removes [folder] and everything in it through nio, which keeps each name's bytes where java.io would not. */
private class RemoveTreeAction(private val folder: File) : Action<Task> {
    override fun execute(task: Task) {
        removeTree(folder.toPath())
    }

    private fun removeTree(path: java.nio.file.Path) {
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            Files.newDirectoryStream(path).use { entries -> entries.forEach(::removeTree) }
        }
        Files.deleteIfExists(path)
    }
}

/** Only files and strings, so the configuration cache can store it. */
private class PreopenDriverAction(
    private val root: File,
    private val drivers: File,
) : Action<Task> {
    override fun execute(task: Task) {
        root.mkdirs()
        val files = drivers.listFiles { file -> file.isFile && file.extension == "mjs" }.orEmpty()
        val rewrite = DRIVER_REWRITE.format(jsonString(root.absolutePath))
        val holding = files.filter { DRIVER_CALL in it.readText() }
        if (holding.isEmpty()) fail("no .mjs in $drivers holds `$DRIVER_CALL`")
        for (file in holding) {
            val text = file.readText()
            when {
                DRIVER_MARKER in text -> file.writeText(text.replace(DRIVER_MARKER, rewrite))
                rewrite in text -> Unit
                else -> fail("$file holds neither `$DRIVER_MARKER` nor the pre-open rewrite")
            }
        }
    }

    private fun jsonString(value: String): String = buildString {
        append('"')
        for (char in value) {
            when {
                char == '"' -> append("\\\"")
                char == '\\' -> append("\\\\")
                char < ' ' || char == '\u2028' || char == '\u2029' -> append("\\u%04x".format(char.code))
                else -> append(char)
            }
        }
        append('"')
    }

    private fun fail(reason: String): Nothing = throw GradleException(
        "WASI test driver changed, so /tmp cannot be pre-opened: $reason. A Kotlin upgrade changed the generated " +
            "driver; kotlinx-io's build names it KT-65179.",
    )
}
