package com.fromwau.kern.result

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private sealed interface CrudError : ResultError {
    data class NotFound(val id: Long) : CrudError
    data class NotPositive(val id: Long) : CrudError
    data object BlankName : CrudError
    data object NoConnection : CrudError
    data class DbError(val cause: Throwable) : CrudError
}

/** What the data layer's [CrudError] is mapped to once it crosses the boundary. */
private sealed interface ApiError : ResultError {
    data class NoSuchUser(val id: Long) : ApiError
    data class BadId(val id: Long) : ApiError
    data object BadName : ApiError
    data object Unavailable : ApiError
}

private fun CrudError.toApiError(): ApiError = when (this) {
    is CrudError.NotFound -> ApiError.NoSuchUser(id)
    is CrudError.NotPositive -> ApiError.BadId(id)
    CrudError.BlankName -> ApiError.BadName
    CrudError.NoConnection, is CrudError.DbError -> ApiError.Unavailable
}

class ResultTest {
    private data class User(val id: Long, val name: String)

    // a fake room query call
    @Suppress("RedundantSuspendModifier")
    private suspend fun internalFindUserById(id: Long): User? {
        return when (id) {
            99L -> throw RuntimeException("internal db error") // fake a db error
            1L -> User(1, "John")
            2L -> User(2, "Jane")
            3L -> User(3, "Jack")
            else -> null
        }
    }

    // this is how you would wrap a room query in a Result type, returning an error
    // if the user is not found or if the id is invalid
    private suspend fun findUserById(id: Long): Result<User, CrudError> {
        return try {
            if (id <= 0) return Err(CrudError.NotPositive(id))

            val user = internalFindUserById(id)
            if (user == null) {
                Err(CrudError.NotFound(id))
            } else {
                Ok(user)
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            return Err(CrudError.DbError(e))
        }
    }

    private suspend fun deleteUserById(id: Long): EmptyResult<CrudError> = findUserById(id).map { }

    // a wrapper that can fail on its own and hands back whatever its block returned, so a fallible block nests
    private suspend fun <T> withConnection(
        open: Boolean,
        block: suspend () -> T,
    ): Result<T, CrudError> = if (open) Ok(block()) else Err(CrudError.NoConnection)

    // a second fallible step, which is the shape flatMap exists to chain onto the first
    private fun renameTo(user: User, name: String): Result<User, CrudError> =
        if (name.isBlank()) Err(CrudError.BlankName) else Ok(user.copy(name = name))

    @Test
    fun `Ok and Err construct a success and a failure`() = runTest {
        assertEquals(Ok(User(1, "John")), findUserById(1))
        assertEquals(Err(CrudError.NotFound(4)), findUserById(4))
        assertEquals(Err(CrudError.NotPositive(0)), findUserById(0))
    }

    @Test
    fun `EmptyResult succeeds without carrying a value`() = runTest {
        assertEquals(Ok(Unit), deleteUserById(1))
        assertEquals(Err(CrudError.NotFound(4)), deleteUserById(4))
        assertNull(deleteUserById(4).getOrNull())
    }

    @Test
    fun `a thrown query failure is caught as a typed error`() = runTest {
        val failed = assertIs<CrudError.DbError>(findUserById(99).errorOrNull())
        assertEquals("internal db error", failed.cause.message)
        assertNull(findUserById(1).errorOrNull())
    }

    @Test
    fun `map getOrElse getOrNull and fold read both cases`() = runTest {
        assertEquals(Ok("John"), findUserById(1).map { it.name })
        assertEquals("John", findUserById(1).map { it.name }.getOrElse { "anonymous" })
        assertEquals("anonymous", findUserById(4).map { it.name }.getOrElse { "anonymous" })

        assertEquals(User(2, "Jane"), findUserById(2).getOrNull())
        assertNull(findUserById(4).getOrNull())
        assertEquals(CrudError.NotFound(4), findUserById(4).errorOrNull())

        assertEquals("Jane", findUserById(2).fold(onSuccess = { it.name }, onError = { "none" }))
        assertEquals("none", findUserById(4).fold(onSuccess = { it.name }, onError = { "none" }))
    }

    @Test
    fun `flatMap chains a second step that can itself fail`() = runTest {
        assertEquals(Ok(User(1, "Jane")), findUserById(1).flatMap { renameTo(it, "Jane") })

        // The second step's failure is the result, even though the first step succeeded.
        assertEquals(
            Err(CrudError.BlankName),
            findUserById(1).flatMap { renameTo(it, "") },
        )
    }

    @Test
    fun `flatMap does not run its transform on an error`() = runTest {
        var ran = false

        val result = findUserById(4).flatMap {
            ran = true
            renameTo(it, "unreachable")
        }

        assertEquals(Err(CrudError.NotFound(4)), result)
        assertFalse(ran, "the transform must not run once the chain has already failed")
    }

    @Test
    fun `flatten unwraps a result nested in a result`() = runTest {
        assertEquals(Ok(User(1, "John")), withConnection(open = true) { findUserById(1) }.flatten())
        assertEquals(Err(CrudError.NotFound(4)), withConnection(open = true) { findUserById(4) }.flatten())
        assertEquals(
            Err(CrudError.NoConnection),
            withConnection(open = false) { findUserById(1) }.flatten(),
        )
    }

    @Test
    fun `flatten with a mapper hands back an inner success`() {
        val nested: Result<Result<Int, ApiError>, CrudError> = Ok(Ok(1))

        assertEquals(Ok(1), nested.flatten { ApiError.Unavailable })
    }

    @Test
    fun `flatten with a mapper keeps an inner error as it is`() {
        val nested: Result<Result<Int, ApiError>, CrudError> = Ok(Err(ApiError.NoSuchUser(7)))

        assertEquals(Err(ApiError.NoSuchUser(7)), nested.flatten { ApiError.Unavailable })
    }

    @Test
    fun `flatten with a mapper maps an outer error into the inner error type`() {
        val nested: Result<Result<Int, ApiError>, CrudError> = Err(CrudError.NotFound(4))

        val flat = nested.flatten { it.toApiError() }

        assertEquals(Err(ApiError.NoSuchUser(4)), flat)
    }

    @Test
    fun `flatten with a mapper does not call it on a success`() {
        val nested: Result<Result<Int, ApiError>, CrudError> = Ok(Err(ApiError.Unavailable))
        var calls = 0

        val _ = nested.flatten {
            calls++
            ApiError.Unavailable
        }

        assertEquals(0, calls)
    }

    @Test
    fun `mapError and orElse change the error type`() = runTest {
        val mapped: Result<User, ApiError> = findUserById(4).mapError { it.toApiError() }
        assertEquals(Err(ApiError.NoSuchUser(4)), mapped)

        val recovered: Result<User, ApiError> = findUserById(4).orElse { Ok(User(0, "guest")) }
        assertEquals(Ok(User(0, "guest")), recovered)

        val untouched: Result<User, ApiError> = findUserById(1).orElse { Ok(User(0, "guest")) }
        assertEquals(Ok(User(1, "John")), untouched)
    }

    @Test
    fun `onSuccess and onError pass the result through unchanged`() = runTest {
        var failed: CrudError? = null
        val failure = findUserById(4)
            .onSuccess { error("unreachable") }
            .onError { failed = it }
        assertEquals(CrudError.NotFound(4), failed)
        assertEquals(Err(CrudError.NotFound(4)), failure)

        var found: String? = null
        val success = findUserById(1)
            .onSuccess { found = it.name }
            .onError { error("unreachable") }
        assertEquals("John", found)
        assertEquals(Ok(User(1, "John")), success)
    }

    @Test
    fun `isSuccess and isError smart cast the result to the case they confirm`() = runTest {
        val found = findUserById(1)
        val missing = findUserById(4)

        assertTrue(found.isSuccess())
        assertFalse(missing.isSuccess())
        assertTrue(missing.isError())
        assertFalse(found.isError())

        if (found.isSuccess()) assertEquals("John", found.value.name)
        if (missing.isError()) assertEquals(CrudError.NotFound(4), missing.error)
        if (!found.isError()) assertEquals("John", found.value.name)
        if (!missing.isSuccess()) assertEquals(CrudError.NotFound(4), missing.error)
    }
}
