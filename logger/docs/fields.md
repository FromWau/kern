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
- It runs only when some sink takes the entry's level, or during a hold.
- It runs on one thread at a time, so another thread that logs through the same logger waits until it returns.
- The entry copies the map, so the block may return the same map every time and change it later.
- Calls add up: `log.fields { a }.fields { b }` adds both. On a key in both, the later `fields` wins. The fields of the
  log call itself win over all.

A throw from the block is caught. It is written with its stack trace to standard error and to the sinks, once for each
class of throw from this block, so a block that always throws does not flood the log. Each entry is still logged with its
other fields, and has `fields=<fields threw IllegalStateException>` in place of the missing ones.

## What a block may do

Read values that are already there, such as a property, a `ThreadLocal` or the `MDC`. Do not wait in the block for
another thread or coroutine, nor for a lock that a thread may hold while it logs. The log call waits for the block, and
so does every other thread that logs through the same logger.

A block is never run while it is already running. An entry logged meanwhile has
`fields=<fields skipped, their block was running already>` in place of the fields of that block. It keeps its message,
the fields of its call and those of other `fields { }`. This happens in two cases:

- The entry is logged on the thread that runs the block. Either the block itself logs, or it calls `runBlocking`, which
  runs other coroutines on that thread meanwhile. The entry of such a coroutine lacks these fields too, although it has
  nothing to do with the block. Through a logger with another block it has the fields of that one.
- The entry is logged on another thread, and the block has not returned after about 100 ms. The logger then takes the
  block to be waiting for that thread, and says so in one line on standard error, once for each block. From then on
  calls wait about 10 ms for that block.

So a block that waits for a thread that logs through the same logger costs time and fields, but does not hang your app.
One thing the logger cannot stop is a block that makes a new logger each time, with a new block that does the same on
yet another thread. On one thread it stops after four blocks inside each other.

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
`MDCContext()` from `kotlinx-coroutines-slf4j` to its context. It puts back the values it was made with each time the
coroutine resumes, so an `MDC.put` inside the coroutine is lost at its next suspension. To keep it,
run the code after the `MDC.put` in `withContext(MDCContext())`.
