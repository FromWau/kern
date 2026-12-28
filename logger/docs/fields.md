# Fields on every entry

How `fields` adds the same fields to all entries of a logger, and how to fill them from a request or from SLF4J's
MDC.

Part of [`logger`](../README.md).

## A logger with fields

`fields` returns a logger that adds the given fields to each entry:

```kotlin
val log = Log.tag("Checkout").fields("request" to request.id)

log.i("order" to 7) { "paid" }
```

```
2026-08-11T14:34:56.789+02:00 INFO    Checkout - paid request=r1 order=7
```

`fields` is there on a logger with a tag, not on `Log` itself. The logger you called it on stays as it was. Hand the new
one to the code that works on the request.

The fields are read once, when you call `fields`. No code of yours runs for an entry, and no log call waits for another
because of them. As with the fields of a log call, a value is turned into text when a sink writes the entry, so pass
values that will not change.

Calls add up: `log.fields("a" to 1).fields("b" to 2)` adds both. On a key in both, the later `fields` wins. The fields
of the log call itself win over all.

## Values that change

Pass a block for values that must be read anew for each entry:

```kotlin
val log = Log.tag("Checkout").fields {
    "user" to session.user
    if (session.isTest) "test" to true
    putAll(session.labels)
}
```

- `"user" to value` adds a field, and `putAll` adds all of a map.
- **`to` makes no `Pair` here**, so `mapOf("user" to value)` does not compile in the block. Write the fields one by
  one, or `Pair("user", value)` where you need one, as in `log.d(Pair("cached", true)) { "read" }`.
- The compiler does not catch every such pair: `"items" to listOf("a" to 1)` compiles. It adds a field `a=1`, and
  `items` is a list that holds only `Unit`. Write `listOf(Pair("a", 1))`.
- The key must be a `String`. With any other, a `String?` included, `to` is the standard library's and adds nothing.
- **Only what you add counts.** The block's last value is ignored, so `fields { session.labels }` adds nothing. Write
  `fields { putAll(session.labels) }`.
- The block runs once for each entry, on the thread that logs, whatever the number of sinks.
- It runs only when some sink takes the entry's level, or during a hold.
- One thread at a time runs it. Others that log through the same logger wait for their turn.
- The entry copies a map given to `putAll`, so you may change that map later.
- Both forms can follow each other in any order, and the later call wins.

A throw from the block is caught. It is written with its stack trace to standard error and to the sinks. That is done
once for each class of throw for the life of the block, and for at most 64 classes, so a block that always throws does
not flood the log. The same class thrown again a day later is not reported again, whatever its cause. But each entry is
still logged with its other fields, and has `fields=<fields threw IllegalStateException>` in place of the block's. A
block that throws halfway adds none of its fields, not even those before the throw.

## What a block may do

Read values that are at hand, such as a property, a `ThreadLocal` or the `MDC`. A block must not wait for the pool it is
logged from. Do not wait in it for any other thread or coroutine either, nor for a lock that a thread may hold while it
logs, such as that of a `@Synchronized` property. The log call waits for the block.

An entry can be logged while the block runs already:

- **On the thread that runs the block**, when the block itself logs. The block is not run again for that entry. The same
  happens when the block calls `runBlocking`, which runs other coroutines on that thread meanwhile: their entries lack
  the fields too, although they have nothing to do with the block. An entry logged through a logger with another block
  has the fields of that one, up to four blocks inside each other.
- **On another thread.** The block runs on one thread at a time, so the call waits for its turn. After 100 ms in all,
  for every `fields { }` of the logger together, kern gives up on waiting and logs the entry without the fields of that
  block. The first time this happens for a block, a line on standard error says so and names the likely causes.

No entry is lost for this. One without the fields of a block has
`fields=<fields skipped, their block was running already>` in their place, and keeps its message, the fields of its call
and those of the blocks that did run. When one block uses up the 100 ms, the call no longer waits for the next ones: it
skips each that another thread is running at that moment, and runs the others.

The 100 ms are the time of one log call. An entry that a block logs itself has 100 ms of its own, so the call around it
can take several times that. A pause of the whole program longer than 100 ms, such as a long garbage collection, can
cost an entry these fields too.

Kern cannot help with a block that waits for other threads in every case. These can still hang your app:

- The block waits for work on the pool it is logged from, and that pool has one thread. With several blocks that do so,
  a pool with no more threads than there are blocks can hang too. A `fields { }` called for each request makes
  a new block each time, so there a block must never wait for the pool it is logged from, however many threads that
  pool has.
- The block makes a new logger each time, with a new block that does the same on yet another thread.

A run that hangs costs each call on another thread the 100 ms at first. From a second after a call first gave up on it,
calls skip the block without waiting, until that run is over. They also do so for a run that 1,000 threads wait for
already. Standard error tells only of a call that waited until its 100 ms were used up, not of one that skipped the
block without waiting.

## Fields of a request

The logger keeps no hidden context. It adds only what you put in a call or in `fields`, so you can read in the code
where a field comes from. To avoid passing a logger through every function, pass the request as a
[context parameter](https://kotlinlang.org/docs/context-parameters.html):

```kotlin
class Request(val id: String, val user: String)

private val log = Log.tag("Checkout")

context(request: Request)
fun TaggedLogger.ofRequest(): TaggedLogger = fields("request" to request.id, "user" to request.user)

context(request: Request)
fun pay(order: Int) {
    log.ofRequest().i("order" to order) { "paid" }   // request=r1 user=ada order=7
}

context(Request("r1", "ada")) { pay(order = 7) }
```

## Fields from the MDC

On the JVM, a framework may already keep such values in SLF4J's `MDC`. Read them in the block:

```kotlin
private val log = Log.tag("Checkout").fields { putAll(MDC.getCopyOfContextMap().orEmpty()) }
```

The `MDC` holds values only with an SLF4J provider on the classpath, such as
[`logger-slf4j`](../../logger-slf4j/README.md). That one adds the `MDC` by itself to what is logged through SLF4J, but
not to what you log through `Log`.
[Start SLF4J before your threads do](../../logger-slf4j/README.md#the-mdc), or the first requests can lose their values.

The block runs on the thread that logs, so it sees that thread's `MDC`. In a coroutine, which may change threads, add
`MDCContext()` from `kotlinx-coroutines-slf4j` to its context. It puts back the values it was made with each time the
coroutine resumes, so an `MDC.put` inside the coroutine is lost at its next suspension. To keep it,
run the code after the `MDC.put` in `withContext(MDCContext())`.
