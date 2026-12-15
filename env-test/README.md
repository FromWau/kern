# env-test

`FakeVariables` is a test [`Variables`](../env/README.md) that holds exactly the variables you give it, so a test of
code that reads the environment never depends on the machine it runs on.

**Targets:** the same as [`kern:env`](../env/README.md).

## Quick start

```kotlin
dependencies {
    testImplementation("com.fromwau.kern:env-test:$kernVersion")
}
```

The code under test takes a `Variables`. The program passes `SystemVariables`, and the test a `FakeVariables`:

```kotlin
import com.fromwau.kern.env.Variables
import com.fromwau.kern.env.test.FakeVariables
import com.fromwau.kern.result.getOrNull
import kotlin.test.*

fun locale(variables: Variables): String? = variables["LC_ALL"].getOrNull() ?: variables["LANG"].getOrNull()

@Test
fun `the locale comes from LANG when LC_ALL is not set`() {
    assertEquals("de_AT.UTF-8", locale(FakeVariables(mapOf("LANG" to "de_AT.UTF-8"))))
}
```

The rest of this page covers the build setup and what a `FakeVariables` answers.

## Add to your build

```kotlin
dependencies {
    testImplementation("com.fromwau.kern:env-test:$kernVersion")
}
```

- KMP consumers put it in `commonTest`.
- `kern:env` comes along as `api`.
- `FakeVariables` is in the package `com.fromwau.kern.env.test`.
- `FakeVariables()` with no map is an environment where nothing is set.
- It answers for every name in the map as given, an empty name and names holding `=` or NUL too, which `SystemVariables`
  never sets. A name matches exactly, whatever the host.
- `FakeVariables.ofOs(map)` takes names and values as `OsString`s, for a value that is not valid text, such as a POSIX
  folder name whose bytes are not UTF-8: `getOs` answers it as given, `variables[name]` as `VariableError.NotText` and
  `all()` as `VariablesError.NotText`.

## Breaking changes

- `FakeVariables` implements `getOs` and `allOs` of the new `Variables`; `variables[name]` is a
  `Result<String, VariableError>` and `all()` a `Result<Map<String, String>, VariablesError>` (see
  [`kern:env`](../env/README.md#breaking-changes)).

## License

[Apache-2.0](../LICENSE).
