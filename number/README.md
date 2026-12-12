# number

Numbers read the same way on every Kotlin Multiplatform target, where the standard library's own reading differs
between them.

`String.toDouble()` reads a C hex float such as `0x1.8p1` on the JVM and native targets, but throws on JS, wasmJs and
wasmWasi. `hexFloatToDoubleOrNull` reads it alike everywhere, rounded as glibc's `strtod` rounds it.

**Targets:** every target Kotlin offers: JVM, Android, js, wasmJs, wasmWasi, linuxX64, linuxArm64, mingwX64,
macosArm64, iosArm64, iosSimulatorArm64, tvosArm64, tvosSimulatorArm64, watchosArm64, watchosSimulatorArm64,
watchosDeviceArm64, androidNativeArm64, androidNativeX64, androidNativeArm32, androidNativeX86. It has no
platform code, and its tests run on each compiler backend: the JVM, Kotlin/Native on linuxX64, and Node.js.

## Quick start

```kotlin
dependencies {
    implementation("com.fromwau.kern:number:$kernVersion")
}
```

```kotlin
import com.fromwau.kern.number.hexFloatToDoubleOrNull

fun main() {
    println("1.8p1".hexFloatToDoubleOrNull()) // 3.0
    println("1A".hexFloatToDoubleOrNull()) // 26.0: the binary exponent is optional
    println("1p".hexFloatToDoubleOrNull()) // null: an exponent needs digits
}
```

## Add to your build

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.frommhund.xyz/releases")
}

dependencies {
    implementation("com.fromwau.kern:number:$kernVersion")
}
```

- KMP consumers put it in `commonMain`.
- `hexFloatToDoubleOrNull` is in the package `com.fromwau.kern.number`.
- Needs what [every kern module needs](../README.md#requirements).

## Hex floats

`hexFloatToDoubleOrNull` reads the text after a hex float's `0x`: hex digits with at most one point and at least one
digit, then optionally `p` or `P` and a decimal exponent with an optional sign.

- It rounds to the nearest double, a tie to the even one, as glibc's `strtod` and Go's `strconv.ParseFloat` do. The
  tests check it against `strtod`'s own answers, and on the JVM against 20,000 random hex floats read by the JDK.
- Past the largest double the answer is infinity, and at or below half the smallest it is zero, as `strtod` answers.
  An exponent may be of any length.
- Anything else is null. The `0x`, a sign, blanks and `inf` or `nan` are the caller's to read, so a reader of C
  numbers can keep its own rules for them.

## License

[Apache-2.0](../LICENSE).
