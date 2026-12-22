# Fields on every entry

How `fields { }` adds the same fields to all entries of a logger, and how to fill them from a request or from SLF4J's
MDC.

Part of [`logger`](../README.md).

## A logger with fields

`fields { }` returns a logger that adds what the block returns to each entry:

```kotlin
val log = Log.tag("Checkout").fields { mapOf("request" to request.id) }

log.i("order" to 7) { "paid" }
```

```
2026-08-11T14:34:56.789+02:00 INFO    Checkout - paid request=r1 order=7
```

The logger you called it on stays as it was. Hand the new one to the code that works on the request.

- The block runs once for each entry, on the thread that logs, whatever the number of sinks. So a value that changes is
  read anew each time.
- It runs only when some sink takes the entry's level, or during a hold. Keep it quick, since the log call waits for it.
- The entry copies the map, so the block may return the same map every time and change it later.
- Calls add up: `log.fields { a }.fields { b }` adds both. On a key in both, the later `fields` wins. The fields of the
  log call itself win over all.

A throw from the block is caught. It is written with its stack trace to standard error and to the sinks, as a message
block's is. The entry is still logged with its other fields, and has `fields=<fields threw IllegalStateException>` in
place of the missing ones.

The block may log. An entry it logs carries only the fields of its own call and none from any `fields { }`, so a block
that logs through its own logger does not run itself again.

## Fields of a request

The logger keeps no hidden context. It adds only what you put in a call or in `fields { }`, so you can read in the code
where a field comes from. To avoid passing a logger through every function, pass the request as a
[context parameter](https://kotlinlang.org/docs/context-parameters.html):

```kotlin
class Request(val id: String, val user: String)

private val log = Log.tag("Checkout")

context(request: Request)
fun TaggedLogger.ofRequest(): TaggedLogger = fields { mapOf("request" to request.id, "user" to request.user) }

context(request: Request)
fun pay(order: Int) {
    log.ofRequest().i("order" to order) { "paid" }   // request=r1 user=ada order=7
}

context(Request("r1", "ada")) { pay(order = 7) }
```

## Fields from the MDC

On the JVM, a framework may already keep such values in SLF4J's `MDC`. Read them in the block:

```kotlin
private val log = Log.tag("Checkout").fields { MDC.getCopyOfContextMap().orEmpty() }
```

The block runs on the thread that logs, so it sees that thread's `MDC`. In a coroutine, which may change threads, add
`MDCContext()` from `kotlinx-coroutines-slf4j` to its context.
