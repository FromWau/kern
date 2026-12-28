# Colour

The styles you can use, the rules that decide whether a stream gets escape codes, and where styled text
behaves differently from a `String`.

Part of [`terminal`](../README.md).

## The palette

- Colours: `black`, `red`, `green`, `yellow`, `blue`, `magenta`, `cyan`, `white`, `brightBlack`.
- Styles: `bold`, `dim`, `italic` and `underline`.
- `plain`, which adds nothing.

Combine styles with `+`: `(bold + red)("failed")`. Two colours in one style write both codes in number order. The
terminal shows the last, so `red + green` and `green + red` both show green.

- A style takes any mix of strings and `Styled` pieces.
- Text after a nested piece is written in the outer style again. An empty piece writes nothing.
- Join pieces with `+`: `red("a") + " b"` is `Styled`.
- Join a list with `joinToStyled`: `listOf(red("a"), "b").joinToStyled(dim(" | "))` is `Styled`. `joinToString`
  gives the plain text; use `joinToStyled` to keep the styles.
- `toString()` and a string template give the plain text, never escape codes.
- To hand styled text to something that is not a `Terminal`, `render(ansi)` gives the string with or without codes.

## What `ansi` actually decides

The rules, highest precedence first:

| rule | effect |
|---|---|
| `NO_COLOR` set and non-empty | off, always ([no-color.org](https://no-color.org)) |
| `FORCE_COLOR` / `CLICOLOR_FORCE` set, not empty, not `0` and not `false` | on, even when piped |
| handle cannot render escapes | off |
| `CLICOLOR=0` | off |
| `TERM=dumb` | off |
| otherwise | on when that stream is a real tty |

- Any other value of `FORCE_COLOR` or `CLICOLOR_FORCE` forces, `yes` included.
- The names match as [`kern:env`](../../env/README.md) reads them: exactly, so `no_color` is not `NO_COLOR`, except
  on Windows, whatever runs kern there, where a name matches in any case as Windows matches it.
- Forcing is the one rule that ignores what the handle can render. That is what makes `FORCE_COLOR=1` work for CI
  logs that are captured rather than displayed.
- `ansi` answers for standard output and `errAnsi` for standard error, each from its own stream. That is what
  `ls --color=auto` and git do: a piped stdout loses colour while a stderr still on the terminal keeps it.

**Resolving the environment yourself?** The default terminal uses these two functions. You can call them with your
own lookup, such as `SystemVariables::get` from [`kern:env`](../../env/README.md) or `myEnv::get`:

```kotlin
fun ansiEnabled(isTty: Boolean, env: (String) -> String?, supported: Boolean = true): Boolean
fun resolveColumns(env: (String) -> String?, detected: Int? = null): Int
```

## Sharp edges of colour

- **A `String` on the left wins.** `"a " + red("b")` is a plain `String`. Start with the styled piece, or write
  `plain("a ", red("b"))`.
- **Each line is closed on its own.** The reset goes before every line break, and the next line opens its styles
  again, so `app --color=always | head -1` leaves no colour behind. Line breaks alone are written without codes.
- **Padding counts characters, not columns.** `length`, `padEnd` and `padStart` count the text without the codes a
  style adds: `red(name).padEnd(12)`. They count characters as Kotlin's `String.length` does, so columns line up
  for text whose every character takes one column.
  - A CJK character counts one but takes two columns. A combining accent counts one but takes none. Emoji vary, so
    such text does not line up.
  - A line break counts as one character too, so `red("a\n").padEnd(4)` puts the padding after the break. Pad
    first, then add the newline.
- **Your own escape codes.** An escape code you put inside a `String` piece yourself is written unchanged. That is
  the one way to write a code the palette does not have. `length` and padding count its characters like any other
  text.
- **How each stream is asked.** Native and Android ask with `isatty`. The JVM depends on the system:

  | JVM on  | how it asks                                                                                     |
  |---------|-------------------------------------------------------------------------------------------------|
  | Linux   | each stream on its own, by where `/proc/self/fd` says it goes                                   |
  | macOS   | each stream on its own with `isatty`, on JDK 22 or newer with `--enable-native-access=ALL-UNNAMED` |
  | Windows, and macOS otherwise | stdin and stdout together                                                  |

- **Where the JVM asks stdin and stdout together**, `app < input.txt` prints plain text though stdout is a terminal,
  and `errAnsi` is on only when forced. Set `FORCE_COLOR=1` where that matters. kern does not call `isatty` without
  native access, since the JDK would print a warning.
