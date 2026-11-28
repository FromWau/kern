package com.fromwau.kern.terminal.coroutines

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

internal actual val writing: CoroutineDispatcher = Dispatchers.IO
