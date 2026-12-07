package com.fromwau.kern.permissions

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.permissions.test.FakePermissions
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.flatten
import com.fromwau.kern.result.isSuccess
import com.fromwau.kern.result.mapError
import com.fromwau.kern.result.result
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// The examples of the README and its docs pages, run so they keep matching the API.
class ReadmeSnippets {
    private data class Photo(val bytes: Int)

    private sealed interface CameraError : ResultError {
        data class NotPermitted(val error: RequiringError) : CameraError

        data object Busy : CameraError
    }

    private class Camera(private val answer: Result<Photo, CameraError>) {
        fun capture(): Result<Photo, CameraError> = answer
    }

    private data class Feed(val title: String)

    private data object HttpError : ResultError

    private sealed interface FeedError : ResultError {
        data class NotPermitted(val error: RequiringError) : FeedError

        data class Network(val error: HttpError) : FeedError
    }

    private class Api(private val answer: Result<List<Feed>, HttpError>) {
        fun fetch(): Result<List<Feed>, HttpError> = answer
    }

    private enum class FeedScreen {
        OfferSettings,
        TryLater,
        AskAgain,
        Offline,
    }

    private data object Contacts : Permission {
        override val id = "com.example.contacts"

        override fun androidNames(sdk: Int): List<String> = listOf("android.permission.READ_CONTACTS")
    }

    // Holds nothing and answers every request with [answer].
    private class Answering(private val answer: Result<Granted, NotGranted>) : Permissions {
        override fun granted(permission: Permission): Granted? = null

        override fun grants(permission: Permission): Flow<Granted?> = flowOf(null)

        override suspend fun request(permission: Permission): Result<Granted, NotGranted> = answer

        override fun openSettings(): EmptyResult<SettingsError> = Ok(Unit)
    }

    private data class Workout(val autoPause: Boolean)

    private sealed interface WorkoutError : ResultError {
        data class NotPermitted(val error: RequiringError) : WorkoutError
    }

    private object Tracker {
        fun start(autoPause: Boolean): Result<Workout, WorkoutError> = Ok(Workout(autoPause))

        fun startInBackground(): Result<Unit, TrackError> = Ok(Unit)
    }

    private sealed interface TrackError : ResultError {
        data class NotPermitted(val error: RequiringError) : TrackError
    }

    private data object Location : Permission {
        override val id = "com.example.location"

        override fun androidNames(sdk: Int): List<String> = listOf("android.permission.ACCESS_FINE_LOCATION")
    }

    private data object BackgroundLocation : Permission {
        override val id = "com.example.background-location"

        override fun androidNames(sdk: Int): List<String> = listOf("android.permission.ACCESS_BACKGROUND_LOCATION")
    }

    private enum class CameraScreen {
        Waiting,
        OfferSettings,
        Preview,
    }

    private suspend fun startWorkout(
        permissions: Permissions,
        tracker: Tracker,
    ): Result<Workout, WorkoutError> {
        val autoPause = permissions.request(Permission.ActivityRecognition).isSuccess()
        return permissions
            .requiring(Permission.BodySensors) { tracker.start(autoPause) }
            .flatten(WorkoutError::NotPermitted)
    }

    private suspend fun trackInBackground(
        permissions: Permissions,
        tracker: Tracker,
    ): Result<Unit, TrackError> =
        permissions
            .requiring(Location) {}
            .flatMap { permissions.requiring(BackgroundLocation) { tracker.startInBackground() } }
            .flatten(TrackError::NotPermitted)

    private suspend fun followCamera(
        permissions: Permissions,
        screen: MutableStateFlow<CameraScreen>,
    ) {
        permissions.grants(Permission.Camera).collect { granted ->
            screen.value = if (granted == null) CameraScreen.OfferSettings else CameraScreen.Preview
        }
    }

    private suspend fun takePhoto(
        permissions: Permissions,
        camera: Camera,
    ): Result<Photo, CameraError> =
        permissions.requiring(Permission.Camera) { camera.capture() }.flatten(CameraError::NotPermitted)

    private suspend fun loadFeeds(
        permissions: Permissions,
        api: Api,
    ): Result<List<Feed>, FeedError> = result {
        permissions
            .requiring(Permission.Network) { api.fetch().bind(FeedError::Network) }
            .bind(FeedError::NotPermitted)
    }

    private suspend fun loadFeedsWithoutBlock(
        permissions: Permissions,
        api: Api,
    ): Result<List<Feed>, FeedError> =
        permissions
            .requiring(Permission.Network) { api.fetch().mapError(FeedError::Network) }
            .flatten(FeedError::NotPermitted)

    private fun feedScreen(failure: FeedError): FeedScreen = when (failure) {
        is FeedError.NotPermitted -> when (failure.error.deciding) {
            NotGranted.OnlyInSettings -> FeedScreen.OfferSettings
            NotGranted.NoActivity -> FeedScreen.TryLater
            NotGranted.Denied -> FeedScreen.AskAgain
        }
        is FeedError.Network -> FeedScreen.Offline
    }

    @Test
    fun `a photo is taken once the camera is granted`() = runTest {
        val permissions = Answering(Ok(Granted.Fully))

        assertEquals(Photo(1), takePhoto(permissions, Camera(Ok(Photo(1)))).assertSuccess())
        takePhoto(permissions, Camera(Err(CameraError.Busy))).assertError { it == CameraError.Busy }
    }

    @Test
    fun `a photo the camera is not granted for names why`() = runTest {
        val error = takePhoto(Answering(Err(NotGranted.Denied)), Camera(Ok(Photo(1))))
            .assertError { it is CameraError.NotPermitted }

        assertEquals(NotGranted.Denied, (error as CameraError.NotPermitted).error.deciding)
    }

    @Test
    fun `feeds load once the network is granted`() = runTest {
        val permissions = Answering(Ok(Granted.Fully))
        val feeds = listOf(Feed("kern"))

        assertEquals(feeds, loadFeeds(permissions, Api(Ok(feeds))).assertSuccess())
        assertEquals(feeds, loadFeedsWithoutBlock(permissions, Api(Ok(feeds))).assertSuccess())
    }

    @Test
    fun `a network failure is the error of the work itself`() = runTest {
        val permissions = Answering(Ok(Granted.Fully))

        loadFeeds(permissions, Api(Err(HttpError))).assertError { it == FeedError.Network(HttpError) }
        loadFeedsWithoutBlock(permissions, Api(Err(HttpError))).assertError { it == FeedError.Network(HttpError) }
    }

    @Test
    fun `feeds not granted the network name why`() = runTest {
        val permissions = Answering(Err(NotGranted.OnlyInSettings))

        val error = loadFeeds(permissions, Api(Ok(emptyList()))).assertError { it is FeedError.NotPermitted }

        assertEquals(
            mapOf<Permission, NotGranted>(Permission.Network to NotGranted.OnlyInSettings),
            (error as FeedError.NotPermitted).error.notGranted,
        )
    }

    @Test
    fun `the deciding reason picks the feed screen`() = runTest {
        val api = Api(Ok(emptyList()))
        suspend fun screenFor(answer: NotGranted): FeedScreen =
            feedScreen(loadFeeds(Answering(Err(answer)), api).assertError { it is FeedError.NotPermitted })

        assertEquals(FeedScreen.OfferSettings, screenFor(NotGranted.OnlyInSettings))
        assertEquals(FeedScreen.TryLater, screenFor(NotGranted.NoActivity))
        assertEquals(FeedScreen.AskAgain, screenFor(NotGranted.Denied))
        assertEquals(FeedScreen.Offline, feedScreen(FeedError.Network(HttpError)))
    }

    @Test
    fun `a permission the app defines names its id and Android permission`() {
        assertEquals("com.example.contacts", Contacts.id)
        assertEquals(listOf("android.permission.READ_CONTACTS"), Contacts.androidNames(37))
    }

    @Test
    fun `a workout starts without its optional permission`() = runTest {
        val permissions = FakePermissions(
            granted = mapOf(Permission.BodySensors to Granted.Fully),
            answers = mapOf(Permission.ActivityRecognition to listOf(Err(NotGranted.Denied))),
        )

        assertFalse(startWorkout(permissions, Tracker).assertSuccess().autoPause)
    }

    @Test
    fun `a workout uses its optional permission once granted`() = runTest {
        val permissions = FakePermissions(
            granted = mapOf(Permission.BodySensors to Granted.Fully),
            answers = mapOf(Permission.ActivityRecognition to listOf(Ok(Granted.Fully))),
        )

        assertTrue(startWorkout(permissions, Tracker).assertSuccess().autoPause)
    }

    @Test
    fun `background location is not asked while location is not granted`() = runTest {
        val permissions = FakePermissions(answers = mapOf(Location to listOf(Err(NotGranted.Denied))))

        val error = trackInBackground(permissions, Tracker).assertError { it is TrackError.NotPermitted }

        assertEquals(setOf<Permission>(Location), (error as TrackError.NotPermitted).error.required)
        assertEquals(listOf<Permission>(Location), permissions.requested)
    }

    @Test
    fun `background location is asked after location`() = runTest {
        val permissions = FakePermissions(
            answers = mapOf(Location to listOf(Ok(Granted.Fully)), BackgroundLocation to listOf(Ok(Granted.Fully))),
        )

        trackInBackground(permissions, Tracker).assertSuccess()
        assertEquals(listOf(Location, BackgroundLocation), permissions.requested)
    }

    @Test
    fun `the camera screen follows the grant`() = runTest {
        val permissions = FakePermissions()
        val screen = MutableStateFlow(CameraScreen.Waiting)
        backgroundScope.launch { followCamera(permissions, screen) }

        screen.first { it == CameraScreen.OfferSettings }
        permissions.grant(Permission.Camera)
        screen.first { it == CameraScreen.Preview }
    }
}
