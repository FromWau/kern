# What the current zone is read from

`currentTimeZone()` takes the name of the zone from the system and its rules from kern's own table.

Part of [`time`](../README.md). How to use its answers `Known` and `OffsetOnly` is in
[the current zone](../README.md#the-current-zone).

## By platform

- **Linux, native:** the variable `TZ` as the C library reads it, `TZDIR` included, then the link `/etc/localtime`, then
  `/etc/timezone` if `/etc/localtime` is a copied file. Without any of them it is `UTC`. A rule such as
  `TZ=EST5EDT,M3.2.0,M11.1.0` names no zone, so it gives `OffsetOnly`. So does a name whose file holds another zone: a
  container with the host's `/etc/localtime` mounted keeps the name of its image, such as `Etc/UTC`, while its clock
  runs at the host's zone. Older zone data on the system matters only if it gives a wrong offset right now, or if it
  differs from kern's table in the coming year and in each of the last five. The zone is then `OffsetOnly` too.
  A wrong name can go unnoticed only while both zones show the same time and shared their rules until a few years ago.
- **Apple, native:** `TZ` in the same way, then the device's setting.
- **Windows, native:** the system's setting. Windows has one zone for several countries, so a PC in Vienna answers
  `Europe/Berlin`. When the user switched off the automatic change to summer time, it is `OffsetOnly`.
- **JVM and Android:** the name of `java.util.TimeZone.getDefault()`, with the rules of kern's table. The
  zone is right on an outdated JDK too, where `java.time` in the same program can show another time. A default a
  program made up without the rules of its name, such as `SimpleTimeZone(3600000, "UTC")`, gives `OffsetOnly`. A
  desktop JVM reads the system's setting once, at its start.
- **Node.js and browsers:** the zone `Intl` names, if `Date` runs at that zone's offset now. If not, `Date` is right.
- **WASI:** the variable `TZ`, read as on Linux, else `UTC`. The host decides whether your program sees it: wasmtime
  passes it with `--env TZ=Europe/Vienna`, or with its whole environment under `-S inherit-env`.

## Two cases that can surprise you

- **Linux without tzdata**, as in many container images. The C library then runs at UTC, `date` too, whatever zone is
  set. `currentTimeZone()` answers the zone that was set, `Known(Asia/Tokyo)`, as the rules come from its own table.
  The same goes for a single name the installed tzdata lacks, such as `US/Pacific` on Debian 13 without the package
  `tzdata-legacy`.
- **A `TZ` the JVM or Node.js reads in its own way.** For `TZ=GMT+3` the C library, native programs and Node.js run
  three hours behind UTC, and the JVM three hours ahead. `TZ=EST5EDT,M3.2.0,M11.1.0` has no summer time on the JVM,
  and Node.js ignores it for the system's zone. `currentTimeZone()` follows the clock its own program runs by.
