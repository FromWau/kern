# What an entry becomes

Where each part of a log entry lands on an event, a breadcrumb and a log, and how field values read there.

Part of [`logger-sentry`](../README.md).

Each part of an entry lands in a place of its own on each destination:

| entry         | event                                              | breadcrumb       | log                   |
|---------------|----------------------------------------------------|------------------|-----------------------|
| level         | its Sentry level (see below)                       | the same         | its Sentry log level  |
| time          | when it was logged                                 | the same         | the same              |
| tag           | the tag `tag`                                      | category         | attribute `tag`       |
| message       | the title, or extra `message` beside a throwable   | message          | body                  |
| fields        | extras as text, [tags and user](../README.md#on-a-server) | data             | attributes            |
| `ResultError` | extra `error`, tag `error.type`          | data `error`, `error.type` | attributes `error`, `error.type` |
| throwable     | the exception                            |                  | attributes `exception.type`, `exception.message` |

**Levels.**

- `VERBOSE` is `debug` on an event and a breadcrumb, and `trace` on a log.
- `DEBUG`, `INFO`, `WARN` and `ERROR` keep their names. `WARN` is `warning` on an event and a breadcrumb.
- `WTF` is `fatal`.

**Time.** An entry carries the time it was logged, so one replayed by `Log.holdUntilConfigured()` or held under
`SinkFailure.Retry` keeps its time.

**Types.**

- `error.type` names the error by its class, such as `PaymentError.Declined`, as
  [Grouping into issues](../README.md#grouping-into-issues) explains.
- `exception.type` is the throwable's class name. It is left out when the class has none.
- `exception.message` is left out when the throwable has no message. It is `<message threw X>` when reading it
  throws, and that throw is reported with its stack trace on standard error and to the logger's other sinks.
- No stack trace goes into a log.

## Details: field values

Field values and the entry's `ResultError` read as [kern:logger renders them](../../logger/README.md#fields).

- An array or a collection reads as its contents, `[1, 2]`, also inside a list or a map.
- A container that holds itself reads as `(this Collection)` or `(this Map)`.
- A `toString()` or an iteration that throws reads as `<toString() threw X>`, so the entry still goes out. The throw is
  reported as kern:logger reports it.

A log and a breadcrumb keep a field's type for a `String`, `Int`, `Long`, `Short`, `Byte`, `Float`, `Double` or
`Boolean`.

- A `Short` or a `Byte` goes to a log as an integer.
- Any other `Number` goes as its text.
- A `NaN` or an infinity goes as the text `NaN`, `Infinity` or `-Infinity`, since Sentry cannot send it as a number.
- A field whose value is null is left out, since Sentry has no place for it.

