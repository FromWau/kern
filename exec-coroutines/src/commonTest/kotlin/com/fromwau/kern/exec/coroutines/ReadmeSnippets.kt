package com.fromwau.kern.exec.coroutines

import com.fromwau.kern.exec.Child
import com.fromwau.kern.exec.Command
import com.fromwau.kern.exec.ChildEvent
import com.fromwau.kern.exec.ExecError
import com.fromwau.kern.exec.Signal
import com.fromwau.kern.exec.SystemStarter
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrNull
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

// The README's samples, compiled here so they keep compiling without warnings. The tests at the end run the quick
// starts; nothing calls the rest.

private suspend fun startServer(): Child? = when (val started = SystemStarter.awaitStart(Command(listOf("./server")))) {
    is Result.Success -> started.value
    is Result.Error -> {
        println("did not start: ${started.error}")
        null
    }
}

private suspend fun printUntilReady(child: Child) {
    child.events()
        .takeWhile { event -> !(event is ChildEvent.Output && "ready" in event.text) }
        .collect { event -> if (event is ChildEvent.Output) print(event.text) }
}

private suspend fun exitCode(child: Child): Int? = when (val exit: Result<Int, ExecError> = child.awaitExit()) {
    is Result.Success -> exit.value
    is Result.Error -> {
        println("no exit code: ${exit.error}")
        null
    }
}

private suspend fun killAfterTimeout(child: Child) {
    val _ = withTimeoutOrNull(5.seconds) { child.awaitExit() } ?: child.stop(Signal.Kill)
}

private suspend fun currentBranch(): String? {
    val git = Command(listOf("git", "branch", "--show-current"))
    return SystemStarter.run(git, timeout = 5.seconds).getOrNull()?.stdout?.trim()
}

// exec's quick start, which runs through this module. Its main is renamed so that this file declares no entry point.
private fun listFilesMain() = runBlocking {
    when (val ls = SystemStarter.run(Command(listOf("ls", "-la")), timeout = 10.seconds)) {
        is Result.Success -> print(ls.value.stdout)
        is Result.Error -> println("ls did not finish: ${ls.error}")
    }
}

// The quick start's main, renamed as exec's is.
private fun currentBranchMain() = runBlocking {
    println("on branch ${currentBranch() ?: "none"}")
}

class ReadmeSnippetsTest {
    @Test
    fun `the quick start prints the current branch or none`() {
        currentBranchMain()
    }

    @Test
    fun `the exec quick start runs ls to its end and prints what it wrote`() {
        listFilesMain()

        val ls = runBlocking { SystemStarter.run(Command(listOf("ls", "-la")), timeout = 10.seconds) }
        assertEquals(0, ls.getOrNull()?.exitCode)
    }
}
