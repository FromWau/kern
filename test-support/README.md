# test-support

Helpers kern's own tests share, so that a fix to one, a time limit or a decoding detail, reaches every module's tests
at once. Not published (`kern.publish=false` in its `gradle.properties`): only kern's test source sets depend on it.

- `eventually(timeout) { … }` waits until a condition holds, in real time, and fails the test when it has not;
  `becomesTrue(timeout) { … }` answers whether it did. `realDelay` waits real time inside `runTest`.
- `Path.io` is a kern `Path` as kotlinx-io's, for a test that sets up or checks files through kotlinx-io's own calls.
- On the JVM, `javaCommand(MainClass::class, args, jvmArgs)` builds the command line for a child JVM on the tests'
  own runtime and class path, and `runToEnd(command, timeout, environment)` runs a command to its end with its
  output merged, killing it at the timeout.
- On the JVM, `nativeImageMetadataOrNull("fs-jvm")` is the GraalVM Native Image metadata a module's jar carries, and
  `nativeImageMetadata` the text it should be for the C calls and the reflection the module makes.
- On Linux, `runShell(script, limit)` runs a shell script under `timeout` and answers its exit code, or minus the
  signal that ended it, with its whole output decoded once. `withFileSizeLimit(bytes) { … }` makes every write past
  `bytes` fail with EFBIG, as a full disk does.
