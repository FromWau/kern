# host

Facts about the process kern runs in, answered once so that every kern module reads them the same way: which OS this
is, this process's effective user, and what a system error number means.

It is not meant for your code. Everything in it but two types is marked `@InternalKernApi`, so using it does not
compile without an opt-in, and it may change in any release. It is published only because the kern modules that use
it are. The two your code does meet are `SystemCause`, why the system refused a call, carried by the errors of `fs`,
`exec`, `socket`, `terminal` and others, and `NativeUnavailable`, why kern cannot call the system's C library from
this JVM, make a call on the web (a browser, a lock call on WASI or Node.js, or WASI with no folder pre-opened), or
reach a time zone database (WASI, a JavaScript runtime without `Intl` offsets, or a Windows without `icu.dll`).

**Targets:** the same as [`kern:env`](../env/README.md).

## The facts

- **`hostOs`**, from common code on every target. A native build knows its OS from the target it was built for. The
  JVM reads `os.name` once: a name holding `mac` or `darwin` is macOS, then one holding `win` is Windows, `Linux` is
  Linux, anything else `Other`. Android is `Android`, also on its JVM.
- **`nativeUnavailableHere`** on the JVM and Android: why this JVM cannot call Linux's libc through the foreign
  function API with kern's constants, which hold for x86_64 and aarch64 Linux only, as a `NativeUnavailable`, or
  null when it can. `nativeUnavailable(os, osArch)` answers the same for any system and CPU, and `currentLinuxCpu`
  names this JVM's CPU as a `LinuxCpu`, null for one kern holds no layouts for. All three are `@InternalKernApi`,
  for kern's own modules.
- **`effectiveUserId`**, from common code on every target: `geteuid` natively and on Android. The JVM reads the
  owner of Linux's `/proc/self`, else the JDK's `UnixSystem` uid, the real one. It is null where a user has no number:
  on Windows, in a browser and on WASI.
- **`Errno`** and **`SystemCause`**: the error numbers kern tells apart, each with its value on this platform, and the
  cause each stands for, as Rust's `io::ErrorKind` names it. `SystemCause.ofErrno` reads a number, `ofErrnoName` a
  Node error's `code`, and `ofWindowsError` a Win32 error.

The environment's variables are not among these facts: Linux and macOS export no variable naming the OS. Those are
[`kern:env`](../env/README.md)'s.
