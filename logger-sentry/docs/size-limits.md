# Size limits

How much of an entry each destination keeps, what is cut first, and which keys the sink sets itself.

Part of [`logger-sentry`](../README.md).

Fields can be large, so the sink keeps each entry within a budget on each destination:

| destination | budget per entry |
|-------------|------------------|
| event       | 8 KiB            |
| log         | 8 KiB            |
| breadcrumb  | 2 KiB            |

The budget is counted as the JSON Sentry receives, keys and escapes included. It covers the event's extras, the
breadcrumb's data or the log's attributes, with the keys the sink sets there. A log attribute costs more than an
extra, so a log may keep fewer fields than its event.

An entry within its budget goes as it is. Over its budget:

- The longest values are cut first, each to the same size, ending in `…(truncated)`, so short ones such as ids and
  counts stay whole.
- No value is cut below 256 bytes, so one of 256 bytes or less is never cut. Numbers and booleans never are.
- If cutting is not enough, as with thousands of fields or a huge key, whole fields are left out. The costliest go
  first, key and value together. The others keep their order.
- One field `…` then says how many, such as `12 fields left out` or `1 field left out`.

These are never cut: the tag, `error.type`, `exception.type`, the user id, and the message as an event's title, a
breadcrumb's message or a log's body. No value is cleaned.

## Details: what else counts

A log also carries Sentry's own attributes on top, a few hundred bytes depending on your app. They are the SDK, the
server address, the user, the environment and the release. A `user.id` the sink sets from its
[`user` field](../README.md#on-a-server) counts toward the 8 KiB instead.

The sink's own texts are never left out. Each keeps at least 1 KiB, or all of itself when shorter:

- the `ResultError` as `error`
- on an event, the message beside a throwable
- on a log, `exception.message`

Fields are cut and left out before one of those goes below that, so on a breadcrumb the `ResultError` may take half
the budget.

Where the tag and the types sit in the object, they count toward its budget, so a very long one leaves less room for
the fields. Sentry drops a tag value with a newline.

## Sharp edges: an event can still be too big

Sentry rejects an event over 1 MB. An event carries up to 100 breadcrumbs, whose fields take at most 200 KiB
together. Their messages are never cut.

Nor is the exception an event is built from. The throwable's own message and stack, and those of its causes, go
whole, so a very long message or a very deep chain of causes can still take an event past Sentry's limit.

## Keys the sink sets

A field gives way where the sink sets the same key:

| destination      | keys where the sink's value wins                                                      |
|------------------|---------------------------------------------------------------------------------------|
| event extras     | `error`, `message` beside a throwable, `…`                                            |
| event tags       | `tag`, `error.type`, also when named in `tags`                                        |
| breadcrumb data  | `error`, `error.type`, `…`                                                            |
| log attributes   | `tag`, `error`, `error.type`, `exception.type`, `exception.message`, `user.id`, `…`   |

- The sink sets `…` only when fields were left out.
- The sink sets `user.id` on a log only when the `user` field is present.

Elsewhere it stays, so an event keeps a field `tag` as an extra, and a breadcrumb keeps it as data. Sentry's SDK
may overwrite the keys it owns.

