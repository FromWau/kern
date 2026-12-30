# socket

Unix domain sockets from Kotlin, on the JVM and native Linux: connect to a socket file, listen on one, read lines or
bytes, write, and hand file descriptors to the other end. Every failure is a typed error, and a read or write that
waits suspends rather than holding a thread.

**Targets:** JVM (Java 22 and later, on x86_64 and aarch64 Linux), linuxX64.

## Quick start

```kotlin
dependencies {
    implementation("com.fromwau.kern:socket:$kernVersion")
}
```

This program sends one line to the server at a socket file and prints the line it answers. A read or write
suspends, so a plain `main` calls it through `runBlocking`:

```kotlin
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.socket.SocketError
import com.fromwau.kern.socket.UnixSocket
import kotlinx.coroutines.runBlocking

suspend fun ask(path: Path, request: String): Result<String, SocketError> =
    UnixSocket.connect(path).flatMap { socket ->
        socket.use { it.write("$request\n".encodeToByteArray()).flatMap { _ -> it.readLine() } }
    }

fun main() = runBlocking {
    when (val answer = ask(Path("/run/user/1000/myapp.sock"), "status")) {
        is Result.Success -> println("the server says ${answer.value}")
        is Result.Error -> println("no answer: ${answer.error}")
    }
}
```

- `use` closes the socket when the block ends.
- On the JVM, run it with `--enable-native-access=ALL-UNNAMED`, as [Platforms](#platforms) says.

The rest of this page covers the build setup, talking to a server, serving, two connected sockets, passing file
descriptors, how reads and writes behave, the platforms and the errors.

## Add to your build

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.frommhund.xyz/releases")
}

dependencies {
    implementation("com.fromwau.kern:socket:$kernVersion")
}
```

- KMP consumers put it in `commonMain`.
- Everything is in the package `com.fromwau.kern.socket`.
- kern's `result`, `path` and `fs`, and kotlinx-coroutines, come along as `api`: reads suspend and answer a `Result`,
  `lines()` is a `Flow`, a socket's path is a kern `Path`, and `listenPrivately` can fail with `fs`'s `FileError`.
- Needs what [every kern module needs](../README.md#requirements), with JDK 22 or newer on the JVM.

## Talking to a server

`UnixSocket.connect` returns a connected socket, or why there is none:

```kotlin
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.socket.SocketError
import com.fromwau.kern.socket.UnixSocket

suspend fun status(path: Path): Result<String, SocketError> {
    val socket = UnixSocket.connect(path).getOrElse { return Err(it) }
    return socket.use {
        it.write("status\n".encodeToByteArray()).getOrElse { error -> return Err(error) }
        it.readLine()
    }
}
```

| read | returns |
|---|---|
| `readLine(terminator = "\n")` | the next line as UTF-8, without its terminator |
| `readExactly(count)` | exactly `count` bytes |
| `readToEnd()` | every byte until the other end stops writing |
| `lines(terminator = "\n")` | a `Flow` of each line, ending with `Err(SocketError.Closed)` once the other end hangs up |

- What arrives after a line stays for the next read, so a protocol can switch from lines to bytes and miss nothing.
- `write` returns once the system holds all but at most 1 MiB of what you wrote. The rest goes on in the background,
  also after you close the socket, for as long as the other end takes it.
- `finishWriting()` sends what is left and tells the other end nothing more comes, for a peer that reads a request
  to its end.

## Serving

`UnixSocketServer.listen` listens at a path whose folder exists; `listenPrivately` makes the missing folders first,
each one only this user may enter. `serve` hands every client to your block in a coroutine of its own:

```kotlin
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.onError
import com.fromwau.kern.socket.PrivateListenError
import com.fromwau.kern.socket.UnixSocketServer
import com.fromwau.kern.socket.listenPrivately
import com.fromwau.kern.socket.serve

suspend fun serveEcho(path: Path): EmptyResult<PrivateListenError> {
    val server = UnixSocketServer.listenPrivately(path).getOrElse { return Err(it) }
    val stopped = server.serve { client ->
        val line = client.readLine().getOrElse { return@serve }
        client.write("$line\n".encodeToByteArray()).onError { println("client went away: $it") }
    }
    println("stopped serving: $stopped")
    return Ok(Unit)
}
```

Another coroutine closes the server to stop it, such as on a shutdown request.

- `serve` closes each client once your block returns, and returns only after the server is closed and every client
  being served has been, with `SocketError.Closed`.
- A socket file at the path that nothing answers on any more, as a server that died leaves, is replaced. Anything
  else there stays as it is: a server that answers is `ListenError.InUse`, and a regular file, a folder or a link
  is `ListenError.AlreadyExists` with its `FileType`.
- Two servers started at the same moment over one dead socket file can both succeed, the first then out of reach. A
  program that may be started twice takes `fs`'s `singleInstance` lock before it listens.
- Closing the server removes its socket file, so a client then finds `SocketError.NotFound` and not a dead socket.
  Closing it again does nothing.
- A path that is empty or holds a NUL is refused before any system call, on `listen` and `connect` alike, as
  `InvalidPath(path, problem)`: the system would make a socket another path names, which no connect could reach and
  no close could remove. Any other path reaches the system as its bytes, so a name not in UTF-8 works too.
- `accept()` takes one connection, for a server that runs its own loop. Accepts asked for at once take one each, in
  turn.

## Two connected sockets

`UnixSocket.pair()` gives two sockets connected to each other and to nothing else, as `socketpair` makes them. Use
one end in code that talks to a peer, such as a test of a protocol, and play the peer on the other:

```kotlin
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.socket.SocketError
import com.fromwau.kern.socket.UnixSocket

suspend fun pingPong(): Result<String, SocketError> {
    (val client = one, val server = other) = UnixSocket.pair().getOrElse { return Err(it) }
    client.use {
        server.use {
            client.write("ping\n".encodeToByteArray()).getOrElse { return Err(it) }
            return server.readLine()
        }
    }
}
```

Both ends are yours to close.

## Passing file descriptors

A write can carry descriptors, which the other end receives as descriptors of its own:

```kotlin
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.map
import com.fromwau.kern.socket.OwnedFd
import com.fromwau.kern.socket.SocketError
import com.fromwau.kern.socket.UnixSocket

suspend fun handOver(
    socket: UnixSocket,
    file: OwnedFd,
): EmptyResult<SocketError> = socket.write(byteArrayOf(1), fds = listOf(file))

suspend fun takeOver(socket: UnixSocket): Result<OwnedFd?, SocketError> =
    socket.readExactly(1).map { socket.takeReceivedFds(1).singleOrNull() }
```

- The descriptors go with the first byte of the write, so a write with descriptors needs at least one byte, and
  carries at most 253, as many as Linux sends with one message.
- Sending copies them: yours stay open, so close each once you no longer need it.
- One that arrives is there once the byte it came with has been read. `takeReceivedFds(count)` hands out the oldest
  ones first, each an `OwnedFd` for you to close; those nobody took are closed with the socket.
- A process that holds as many descriptors as its limit lets it cannot receive more: the system closes them on the
  way. The read that reaches the bytes they came with is then `SocketError.DescriptorsDropped`. Those bytes are kept,
  and the next read returns them.
- `OwnedFd` closes its descriptor once however often you close it. `dup()` gives a second one on the same file, for a
  part of your program that closes its own.
- Every descriptor this module makes or receives is closed on exec, so a child process you start does not inherit it.

## How it behaves

- One read runs at a time: a read asked for while another runs is `SocketError.ReadInProgress`, and the running one
  goes on. Writes may come from several coroutines at once, each sent whole, and a read and a write may run at once.
- Cancelling a read closes the socket, since a read cut short leaves the stream at a place nobody knows. A write runs
  to its end and only then gives way to a cancellation, so nothing is ever sent half.
- Closing a socket ends a read waiting on it with `SocketError.Closed`, and so is every read or write after. A write
  waiting on it is `Closed` and sends nothing where none of its bytes had gone out, so you may close its descriptors
  at once; where some had, the rest follows and the write succeeds.
- Everything the other end sent before it hung up or reset the connection is read before the hang-up is reported.
- A write to a peer that hung up is `SocketError.Closed`; it never raises SIGPIPE.
- Every suspend call is safe from the main thread. `connect`, `listen` and `listenPrivately` make their system calls
  on `Dispatchers.IO`, or on the `dispatcher` you pass them; reads, writes and accepts never block a thread.
- Every socket and server of the process waits on one epoll, read by one thread. The epoll and the thread are opened
  with the first socket or server and closed with the last one, so a process that closed them all holds neither.

## Platforms

The JVM side calls Linux's libc through the JDK's foreign function API, which is why `socket` needs Java 22 or later.

- **Grant native access.** Run your app with `--enable-native-access=ALL-UNNAMED`, or put `Enable-Native-Access:
  ALL-UNNAMED` in an executable jar's manifest. Without it the JDK prints a warning on first use, and a JDK that
  denies native access (`--illegal-native-access=deny`) answers every connect, listen and pair with
  `Unsupported(why = NativeAccessDenied)`.
- **In a GraalVM Native Image**, GraalVM 25 or newer, it works without a list of your own: the jar carries the
  metadata for the C functions `socket` calls. Pass `--enable-native-access=ALL-UNNAMED` to `native-image`, or the
  image prints the same warning on first use.
- **Only on x86_64 and aarch64 Linux.** A JVM on another system or CPU answers `Unsupported` with `why` `NotLinux`
  or `UnsupportedCpu`.

## Errors

| `SocketError` | when |
|---|---|
| `InvalidPath(path, problem)` | `path` names no socket: `problem` is `Empty` or `Nul`; nothing was asked of the system |
| `NotFound(path)` | nothing is at `path`, or a folder on the way is missing or is a file |
| `Refused(path)` | a socket file is there but nothing accepts on it, as a server that died leaves behind |
| `Closed` | the other end hung up or reset the connection, or this socket or server was closed, before the read or write was done |
| `DescriptorsDropped` | the system closed descriptors the peer sent with the bytes this read reached, as at this process's descriptor limit; the bytes stay for the next read |
| `ReadInProgress` | a read was asked for while another read of the same socket ran |
| `NegativeCount(count)` | `readExactly` was asked for fewer than 0 bytes |
| `FdsWithoutBytes` | a write gave descriptors and no bytes to carry them; nothing was sent |
| `TooManyFds(count)` | a write gave more than 253 descriptors; nothing was sent |
| `Unsupported(why)` | this JVM cannot reach the system's sockets; `why` says why (see [Platforms](#platforms)) |
| `Denied(path)` | this user may not connect to the socket at `path`, or may not search a folder on the way |
| `PathTooLong(path)` | `path` is longer than the 107 bytes a socket address holds |
| `Failed(call, cause, errno)` | the C call `call` failed otherwise, such as `Connect` with `Loop` for a link loop on the way, or `Receive` where a read fails other than by a hang-up; `cause` says why, `errno` is its number |

| `ListenError` | when |
|---|---|
| `InUse(path)` | a server still answers at `path` |
| `AlreadyExists(path, type)` | something else that is not a dead socket file is at `path`; `type` says what |
| `Unsupported(why)` | this JVM cannot reach the system's sockets |
| `InvalidPath(path, problem)` | `path` names no file a socket could be made at, as for `SocketError` |
| `NotFound(path)` | the folder of `path` is missing, or a folder on the way is a file |
| `Denied(path)` | this user may not make a socket file in the folder of `path` |
| `PathTooLong(path)` | `path` is longer than the 107 bytes a socket address holds |
| `Failed(call, cause, errno)` | the C call `call` failed for another reason, as for `SocketError` |

`listenPrivately` answers `PrivateListenError`: `NoFolder(cause)` with `fs`'s `FileError` when a folder could not be
made, or `NoListening(cause)` with the `ListenError`.

## License

[Apache-2.0](../LICENSE).
