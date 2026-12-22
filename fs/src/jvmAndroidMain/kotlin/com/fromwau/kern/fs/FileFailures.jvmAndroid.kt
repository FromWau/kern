package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemLoopException
import java.nio.file.NoSuchFileException
import java.nio.file.ReadOnlyFileSystemException

// A typed exception that arrives as another one's cause still says why.
internal actual fun Throwable.platformCause(): SystemCause = typedCause() ?: cause?.typedCause() ?: SystemCause.Other

private fun Throwable.typedCause(): SystemCause? = when (this) {
    is AccessDeniedException -> SystemCause.Denied
    is NoSuchFileException -> SystemCause.NotFound
    is FileAlreadyExistsException -> SystemCause.AlreadyExists
    is FileSystemLoopException -> SystemCause.Loop
    is ReadOnlyFileSystemException -> SystemCause.ReadOnly
    // Java has no type for a link met by an open that follows none, only these words.
    is IOException if message?.endsWith(NO_LINKS_FOLLOWED) == true -> SystemCause.Loop
    else -> null
}

/** How java.nio ends the message of such an open. */
internal const val NO_LINKS_FOLLOWED = "(NOFOLLOW_LINKS specified)"
