# host

Facts about the process kern runs in, answered once so that every kern module reads them the same way: which OS this
is, and this process's effective user on the JVM.

It is not meant for your code. Everything in it is marked `@InternalKernApi`, so using it does not compile without an
opt-in, and it may change in any release. It is published only because the kern modules that use it are.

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
- **`effectiveUserId`** on the JVM: the owner of Linux's `/proc/self`, as `geteuid` answers natively; elsewhere the
  JDK's `UnixSystem` uid, the real one; null where neither answers, as on Windows.

The environment's variables are not among these facts: Linux and macOS export no variable naming the OS. Those are
[`kern:env`](../env/README.md)'s.
