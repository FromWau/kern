# Crashlytics sink and crash screen: research of 2027-01-01
Read in docs and source by an agent, nothing built or run. "(inferred)" marks conclusions.

## Crashlytics
- Limits: 64 kB of log, oldest lines dropped; the newest 8 non-fatals, sent at the next launch; 64 keys of 1 kB.
  firebase.google.com/docs/crashlytics/android/customize-crash-reports and .../ios/customize-crash-reports
- Android SDK 21.1.1 (minSdk 24), Apple 13.3.0 (iOS 15+). Firebase 12 is the last major on CocoaPods, then SwiftPM.
- iOS: a Kotlin throwable fits `ExceptionModel` with `StackFrame(address:)`. No documented grouping rule for it.
- An unhandled Kotlin exception arrives on iOS as an abort without its trace. `setUnhandledExceptionHook` catches it;
  recording it as fatal needs `FIRCLSExceptionRecordNSException`, a private function of the SDK.
- Ways for iOS: CrashKiOS (Apache-2.0; 1.0.0-beta1 moved to a protocol that Swift implements), own cinterop or SwiftPM
  import (beta, needs a Mac to publish), or an interface that the app's Swift code implements: links nothing, testable
  in CI with a fake. The interface is the recommended one.
- Sinks write on a worker, so a crash handler has to flush before it records.

## Crash screen (a module of its own, no part of the logger)
- Android: possible. Flush, save the report, start an activity in a `:crash` process, then call the previous handler.
  Since Android 10 only while the app has a visible window; otherwise show it at the next start. Guard against loops.
- iOS: no API to quit or relaunch (Apple QA1561). Save in the hook, show at the next launch, without a restart button.
- Desktop: possible; kortex has it (`example/kortex-crash-window`), and its parts could become the shared library.
