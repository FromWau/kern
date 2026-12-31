# ffm

The Linux and macOS numbers and the Linux memory layouts kern's modules hand to libc on the JVM and Android, held once so that exec,
socket, fs and fs-coroutines pass the same values.

It is not meant for your code. Everything in it is marked `@InternalKernApi`, so using it does not compile without an
opt-in, and it may change in any release. It is published only because the kern modules that use it are.

**Targets:** the JVM, which needs JDK 22 for the foreign function API, and Android. It has no native target, since
Kotlin/Native reads the same numbers from the system's own headers.

## What it holds

- **On the JVM and Android, as this system numbers them:** `OpenFlag`, the `open` flags, two of which ARM Linux numbers
  differently from x86_64. `MessageFlag`, `FcntlCommand` and `ControlMessage`, the `MSG_*` flags of `sendmsg` and
  `recvmsg`, the `fcntl` commands kern gives and the `SCM_RIGHTS` control message. `AT_FDCWD`, `AF_UNIX` and `POLLIN`.
- **On the JVM and Android, for Linux alone:** `LINUX_O_PATH`, `LINUX_MSG_CMSG_CLOEXEC` and `LINUX_F_ADD_SEALS`.
  `DescriptorFlag`, the non-blocking and close-on-exec flags of a new descriptor. `MemfdFlag`, `Seal` and `SocketType`,
  the `memfd_create` flags, the `F_SEAL_*` seals and the socket types kern makes.
- **On the JVM:** `SocketMessage`, the `msghdr`, `iovec` and `cmsghdr` layouts of 64-bit Linux, with `cmsgLen` and
  `cmsgSpace`; `PollFd`, the `pollfd` layout; `cString`, a NUL-terminated C string in an `Arena`, from a `String` as
  UTF-8 or from bytes; `libcHandle` and `libcHandleOrNull`, a libc function as a method handle, with `downcallOptions`
  for the options it is made with; and `CapturedErrno`, the errno a call leaves. The two handle functions are inline,
  so the JDK's native-access check sees the kern module that makes the call: an app on the module path grants native
  access to that module, and never to ffm.
