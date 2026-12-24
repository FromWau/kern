# text

kern's own text rules, shared by its modules so that each behaves the same way: how bytes that are not valid UTF-8
decode and encode, and where a line ends, the same on every platform. `exec` decodes a child's output with it, `env` the
variables it reads as bytes, and `terminal` the lines of standard input.

It is not meant for your code. Everything in it is marked `@InternalKernApi`, so using it does not compile without an
opt-in, and it may change in any release. It is published only because the kern modules that use it are.

**Targets:** JVM, Android, js, wasmJs, wasmWasi, linuxX64, linuxArm64, mingwX64, macosArm64, iosArm64,
iosSimulatorArm64, tvosArm64, tvosSimulatorArm64, watchosArm64, watchosSimulatorArm64, watchosDeviceArm64. Its tests run
on each compiler backend: the JVM, Kotlin/Native on linuxX64, Node.js for JS and Wasm, and wasmtime for WASI.

## The rules

- **Invalid UTF-8** becomes `�` (U+FFFD), one for each maximal subpart of an ill-formed sequence, as the Unicode
  standard and WHATWG recommend. A character split between two reads is held until the rest arrives, so the same
  bytes give the same text however they are split. The first two bytes of a surrogate, cut off, count as one part.
- **A line** ends at `\n` or `\r\n`, which it leaves out. A lone `\r` stays in the line, and the last line comes even
  without a `\n` after it. `terminal` splits standard input into lines with it, and `fs` a file `openRead()` opened,
  both through one buffer that lines and raw reads share.
- **An unpaired surrogate** in text is kept: it is written as its own three bytes (`ED A0 80` for U+D800), as WTF-8
  does, and those bytes read back as that surrogate, so any text comes back from its bytes as it was. Such bytes are not
  valid UTF-8, and another program may refuse or replace them. The two halves of a pair written one after the other read
  back as the pair. A path or name shown to people has `�` there instead, since `path` keeps the name itself exactly.
