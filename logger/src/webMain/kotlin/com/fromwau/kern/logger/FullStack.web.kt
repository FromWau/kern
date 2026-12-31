package com.fromwau.kern.logger

// Measured, as an engine compiles this to far smaller frames than what it makes room for: 100 were too few in Firefox,
// and 600 in Node.js for a write that runs out of stack halfway before the engine has compiled what notes that.
private const val STEP_FRAMES = 800

internal actual fun requireStackRoom() {
    val _ = descend(STEP_FRAMES)
}

private fun descend(frames: Int): Int = if (frames == 0) 0 else descend(frames - 1) + 1
