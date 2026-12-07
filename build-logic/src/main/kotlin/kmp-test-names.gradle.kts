// Fails check on a test name in a source set every target compiles that one of them cannot hold, so it shows here
// rather than first on Android or Kotlin/Native.
val checkTestNames = tasks.register<TestNamesCheck>("checkTestNames") {
    description = "Checks that every common test name can be compiled for Android and Kotlin/Native."
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    sources.from(fileTree("src") { include("commonTest/**/*.kt", "androidDeviceTest/**/*.kt") })
    report = layout.buildDirectory.file("checkTestNames/ok.txt")
}
pluginManager.withPlugin("base") { tasks.named("check") { dependsOn(checkTestNames) } }
