import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest

// For a Kotlin/Native target whose tests this host cannot run, such as linuxArm64 on x86-64, writes
// build/remote-tests/<target>.json: each linked test binary, its working directory, arguments and the environment
// its KotlinNativeTest task sets, for a runner of that architecture to run them the way Gradle would:
//
//     ./gradlew linuxArm64TestBinaries linuxArm64RemoteTestManifest
//
// Paths are relative to the root project; environment values are as the task sets them, and "root" names the
// directory they were built in. Only variables the task tracks are listed, not those it inherits from Gradle.

val rootDir: File = isolated.rootProject.projectDirectory.asFile

fun File.fromRoot(): String = if (startsWith(rootDir)) toRelativeString(rootDir) else path

pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
    extensions.getByType<KotlinMultiplatformExtension>().targets.withType<KotlinNativeTarget>().configureEach {
        val targetName = name
        val testTasks = tasks.withType<KotlinNativeTest>().matching { it.targetName == targetName }
        tasks.register<RemoteTestManifest>("${targetName}RemoteTestManifest") {
            description = "Writes the $targetName test binaries with how their test tasks run them."
            group = LifecycleBasePlugin.VERIFICATION_GROUP
            target = targetName
            rootPath = rootDir.path
            rootDirectory = isolated.rootProject.projectDirectory
            testInputs.from(testTasks.map { it.inputs.files })
            // KGP offers no view of the set variables without the inherited ones, so a run that requests this task
            // takes Gradle's whole environment as a configuration cache input.
            tests = provider {
                testTasks.map { test ->
                    RemoteTest(
                        task = test.path,
                        binary = test.executable.fromRoot(),
                        workingDir = File(test.workingDir).fromRoot(),
                        args = test.args,
                        environment = test.trackedEnvironment.mapValues { it.value.toString() },
                    )
                }
            }
            manifest = layout.buildDirectory.file("remote-tests/$targetName.json")
        }
    }
}
