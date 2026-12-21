package com.fromwau.kern.time

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import kotlinx.datetime.FixedOffsetTimeZone
import kotlinx.datetime.IllegalTimeZoneException
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext

/**
 * Finds the time zone [name] names: a zone of the host's time zone database by its IANA name (`Europe/Vienna`), `UTC`,
 * or an offset (`+02:00`).
 *
 * ```kotlin
 * val vienna = timeZoneOf("Europe/Vienna").getOrNull() ?: return
 * println(vienna.offsetAt(Instant.parse("2026-07-01T12:00:00Z")).getOrNull()) // +02:00
 * ```
 *
 * Each target asks its own host's database: the JDK's on the JVM and Android, the system's on native targets,
 * Windows' ICU on Windows, and `Intl`'s on JS and wasmJs, in Node.js or a browser. Their versions differ from host to
 * host, so a zone whose rules changed lately may answer differently on two of them. WASI reaches no database and knows
 * only `UTC` and offsets.
 *
 * A name is matched in its IANA casing on every target, so `europe/vienna` is unknown. A link such as `US/Pacific`
 * keeps its own name as the zone's [Zone.id]. Where `Intl` answers, a link in another casing that `Intl` resolves to
 * a zone of another name, such as `us/pacific`, is still found. The three-letter names that ICU and the JDK add beside
 * IANA's, such as `PST` and `IST`, IANA's placeholder `Factory`, and links IANA dropped such as `SystemV/EST5` and
 * `US/Pacific-New`, are unknown on every target.
 *
 * @return the zone, [TimeZoneError.Unknown] for a name the database lacks or an offset past 18 hours, or
 *   [TimeZoneError.Unsupported] for a region name where no database is reachable.
 */
public fun timeZoneOf(name: String): Result<Zone, TimeZoneError> {
    // kotlinx-datetime reads SYSTEM as the system's own zone on native and JS, and the JVM refuses it.
    if (name == "SYSTEM") return Err(TimeZoneError.Unknown(name))
    if (name in notIanaNames) return Err(TimeZoneError.Unknown(name))
    val zone = kotlinxZoneOrNull(name)
    if (zone is FixedOffsetTimeZone) return Ok(Zone(zone.id, KotlinxRules(zone)))
    return regionZoneOf(name, zone)
}

/** Why [timeZoneOf] found no zone by a name. */
public sealed interface TimeZoneError : ResultError {
    /** The time zone database has no zone [name] in that casing, or [name] is an offset past 18 hours. */
    public data class Unknown(val name: String) : TimeZoneError

    /** No time zone database is reachable from this runtime, for the reason [why] gives with its fix. */
    public data class Unsupported(val why: NativeUnavailable) : TimeZoneError
}

// What ICU (JS, wasmJs, Windows) or the JDK holds beyond IANA's tzdata: the keys of java.time.ZoneId.SHORT_IDS that
// IANA lacks, Factory, and links IANA dropped (Canada/East-Saskatchewan in 2017c; US/Pacific-New and the SystemV/*
// names of the `systemv` file in 2020b).
private val notIanaNames = setOf(
    "ACT", "AET", "AGT", "ART", "AST", "BET", "BST", "CAT", "CNT", "CST", "CTT", "EAT", "ECT", "IET", "IST", "JST",
    "MIT", "NET", "NST", "PLT", "PNT", "PRT", "PST", "SST", "VST", "Factory",
    "US/Pacific-New", "Canada/East-Saskatchewan",
    "SystemV/AST4", "SystemV/AST4ADT", "SystemV/CST6", "SystemV/CST6CDT", "SystemV/EST5", "SystemV/EST5EDT",
    "SystemV/HST10", "SystemV/MST7", "SystemV/MST7MDT", "SystemV/PST8", "SystemV/PST8PDT", "SystemV/YST9",
    "SystemV/YST9YDT",
)

private fun kotlinxZoneOrNull(name: String): TimeZone? = try {
    TimeZoneContext.System.get(name)
} catch (_: IllegalTimeZoneException) {
    null
}

/** The zone [name] names, which is not an offset, where [kotlinx] is what kotlinx-datetime made of it, or null. */
internal expect fun regionZoneOf(
    name: String,
    kotlinx: TimeZone?,
): Result<Zone, TimeZoneError>
