import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.Task
import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * Makes the WASI tests of this module run on wasmtime with `/tmp` pre-opened onto `<build>/wasi-root` and `TMPDIR` set
 * to `/tmp`, as Kotlin's wasmtime runner passes no `--dir`. It also pre-opens `/unlistable` onto
 * `<build>/wasi-unlistable`, a folder holding a name not in UTF-8, and `/unlistable-below` onto
 * `<build>/wasi-unlistable-below`, whose `sub` holds one.
 */
fun Project.wasiTestPreopen() {
    val root = layout.buildDirectory.dir("wasi-root").get().asFile
    val unlistable = layout.buildDirectory.dir("wasi-unlistable").get().asFile
    val unlistableBelow = layout.buildDirectory.dir("wasi-unlistable-below").get().asFile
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
