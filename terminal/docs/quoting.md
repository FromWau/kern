# Printing text you do not control

A file name or a line read from input can hold an escape sequence or a line break. These calls turn it into text
that cannot recolour the terminal or pass for your own output.

Part of [`terminal`](../README.md).

```kotlin
fun String.shellQuoted(forMessage: Boolean = false, always: Boolean = false): String
fun String.escapeControls(keepLayout: Boolean = false): String
```

- `shellQuoted()` matches `ls --quoting-style=shell-escape`: a plain name prints as it is, one with a space or a
  shell character in single quotes (`'my notes.txt'`), one with a single quote and otherwise only spaces, `:` or a
  leading `#` or `~` in double quotes (`"it's.txt"`), and a character that does not print in `$'…'` (`$'\n'`,
  `$'\033'`). Pasted into bash it is the same name, except a brace pattern such as `a{b,c}`, which GNU leaves
  unquoted and bash expands; `always = true` quotes that too.
- `shellQuoted(always = true)` quotes a plain name too (`'notes.txt'`), as `ls --quoting-style=shell-escape-always`
  does, for a word you set apart in a sentence, as GNU's option errors do (`unrecognized option '--nope'`).
- `shellQuoted(forMessage = true)` also quotes a name holding `:`, as GNU's messages do (`cat: 'a:b': No such file
  or directory`), so the colon is not read as the end of the name.
- Running text that holds input, such as an error message quoting a line of a file, is not a name. Write it with
  `escapeControls()` instead, which escapes as `ls --quoting-style=escape` does but leaves spaces alone: an escape
  shows as `\033`, a line break as `\n`, a backslash as `\\`, and the text keeps its shape.
- `escapeControls(keepLayout = true)` keeps line breaks and tabs, for a message of several lines. Use it only when
  every line break in the text is yours: escape each piece of input with `escapeControls()` before you put it in
  such a message, or a line break in the input starts a line that reads like your own.
- Quote only what you print for a person. Output for a program, such as JSON, has its own escaping.
