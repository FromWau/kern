# text

kern's own text rules, shared by its modules so that each behaves the same way: how bytes that are not valid UTF-8
decode and encode, and where a line ends, the same on every platform. `exec` decodes a child's output with it, `env` the
variables it reads as bytes, and `terminal` the lines of standard input.

It is not meant for your code. Everything in it is marked `@InternalKernApi`, so using it warns, and it may change in
any release. It is published only because the kern modules that use it are.

**Targets:** the same as [`kern:env`](../env/README.md).

## The rules

- **Invalid UTF-8** becomes `�` (U+FFFD), one for each maximal subpart of an ill-formed sequence, as the Unicode
  standard and WHATWG recommend. A character split between two reads is held until the rest arrives, so the same
  bytes give the same text however they are split. The JVM's own decoder gives one `�` for an encoded surrogate
  (`ED A0 80`), where this gives three.
- **A line** ends at `\n` or `\r\n`, which it leaves out. A lone `\r` stays in the line, and the last line comes even
  without a `\n` after it. `terminal` splits standard input into lines with it.
- **An unpaired surrogate** in text becomes `�`, as its UTF-8 decodes everywhere else, both when text is written as
  UTF-8 and when its UTF-8 bytes are counted. The JVM's own encoder writes it as `?`. `terminal`, `fs`, `exec` and
  `logger-file` write text with it, `logger` and `env` replace unpaired surrogates with it, and `fs` and `dirs` count
  a name's bytes with it.
