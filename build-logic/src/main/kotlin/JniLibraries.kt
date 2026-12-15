import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SkipWhenEmpty
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import javax.inject.Inject

/** The Android ABIs kern ships native code for, by their jniLibs folder and the clang target each is built for. */
enum class AndroidAbi(
    val folder: String,
    val clangTarget: String,
) {
    Arm64("arm64-v8a", "aarch64-linux-android"),
    Arm32("armeabi-v7a", "armv7a-linux-androideabi"),
    X86("x86", "i686-linux-android"),
    X86_64("x86_64", "x86_64-linux-android"),
}

/** Each C file of [sources] built by the NDK's clang into `<abi>/lib<file name>.so` under [output], for every ABI. */
@CacheableTask
abstract class JniLibraries @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFiles
    @get:SkipWhenEmpty
    @get:IgnoreEmptyDirectories
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    /** Stands for [clang] in the inputs: the path differs between machines, the compiler a version names does not. */
    @get:Input
    abstract val ndkVersion: Property<String>

    @get:Internal
    abstract val clang: RegularFileProperty

    @get:Input
    abstract val minSdk: Property<Int>

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun build() {
        val compiler = clang.get().asFile
        check(compiler.canExecute()) { "NDK ${ndkVersion.get()} is not installed: no $compiler" }
        output.get().asFile.deleteRecursively()
        for (source in sources.files.sorted()) {
            for (abi in AndroidAbi.entries) {
                val library = output.file("${abi.folder}/lib${source.nameWithoutExtension}.so").get().asFile
                library.parentFile.mkdirs()
                exec.exec {
                    commandLine(
                        compiler,
                        "--target=${abi.clangTarget}${minSdk.get()}",
                        "-shared",
                        "-fPIC",
                        "-O2",
                        "-Wall",
                        "-Werror",
                        "-s",
                        // Android 15 needs 16 KB pages for 64-bit libraries; spelled out so no NDK default decides it.
                        "-Wl,-z,max-page-size=16384",
                        "-Wl,-soname,lib${source.nameWithoutExtension}.so",
                        "-o",
                        library,
                        source,
                    )
                }
            }
        }
    }
}

/** Where clang is inside an NDK, for the machine Gradle runs on. */
internal fun ndkClang(): String {
    val os = System.getProperty("os.name").lowercase()
    val host = when {
        os.startsWith("linux") -> "linux-x86_64"
        os.startsWith("mac") -> "darwin-x86_64"
        os.startsWith("windows") -> "windows-x86_64"
        else -> error("The NDK has no toolchain for $os")
    }
    val executable = if (host.startsWith("windows")) "clang.exe" else "clang"
    return "toolchains/llvm/prebuilt/$host/bin/$executable"
}
