# Coming from java.time

The first two rows are `time`'s own functions, the rest is kotlinx-datetime.

Part of [`time`](../README.md).

| java.time | Here |
|---|---|
| `ZoneId.of(name)` | `timeZoneOf(name)` |
| `ZoneId.systemDefault()` | `currentTimeZone().zone` |
| `instant.atZone(zone).toLocalDateTime()` | `instant.toLocalDateTime(zone)` |
| `local.atZone(zone).toInstant()` | `local.toInstant(zone, TransitionHandler.USE_OFFSET_BEFORE)` |
| `zone.rules.getValidOffsets(local)` | `zone.offsetInfoFor(local)` |
| `zone.rules.nextTransition(instant)` | `zone.transitionsAfter(instant).firstOrNull()` |
| `date.atStartOfDay(zone).toInstant()` | `date.atStartOfDayIn(zone)` |
| `instant.atZone(zone).toOffsetDateTime()`, printed | `instant.format(ISO_DATE_TIME_OFFSET, zone.offsetAt(instant))` |

`ISO_DATE_TIME_OFFSET` is in `kotlinx.datetime.format.DateTimeComponents.Formats`, and prints
`2026-07-01T14:00:00+02:00`.

`zone.toJavaZoneId()` takes only the name along. The `ZoneId` has the JDK's rules, not those of this table, so an
outdated JDK can answer another time. It throws for `EST`, `MST`, `HST` and `ROC`, which `ZoneId.of` refuses. The other
way round, `ZoneId.of` accepts `SystemV/EST5` and its family, which IANA dropped.
