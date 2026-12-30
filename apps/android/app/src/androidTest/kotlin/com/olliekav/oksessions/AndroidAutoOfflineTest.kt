package com.olliekav.oksessions

import android.annotation.SuppressLint
import android.content.ComponentName
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.media3.session.legacy.MediaBrowserCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.olliekav.oksessions.playback.MediaItems
import com.olliekav.oksessions.playback.PlaybackService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress

/**
 * Android Auto with no coverage: Try Again instead of an empty list, and the mixes once there's a connection.
 * Connects with the compat browser, as Android Auto does: Media3 doesn't tell the platform's own one about
 * changes to a list.
 */
@SuppressLint("RestrictedApi")
@RunWith(AndroidJUnit4::class)
class AndroidAutoOfflineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val library = (context.applicationContext as OKSessionsApp).library
    private val main = Handler(Looper.getMainLooper())
    private lateinit var car: MediaBrowserCompat

    @Before fun loseCoverage() = runBlocking {
        airplaneMode(true)
        withTimeout(10_000) { while (isOnline()) delay(200) }
        instrumentation.runOnMainSync { library.reset() }
        val connected = CompletableDeferred<Unit>()
        instrumentation.runOnMainSync {
            car = MediaBrowserCompat(context, ComponentName(context, PlaybackService::class.java), object : MediaBrowserCompat.ConnectionCallback() {
                override fun onConnected() { connected.complete(Unit) }
                override fun onConnectionFailed() { connected.completeExceptionally(AssertionError("connection failed")) }
            }, null)
            car.connect()
        }
        withTimeout(5_000) { connected.await() }
    }

    @After fun regainCoverage() = runBlocking {
        main.post { car.disconnect() }
        findCoverage()
    }

    @Test fun tryingAgainListsTheMixesOnceTheresAConnection() = runBlocking {
        val tab = subscribe(MediaItems.MIXES_ID)
        val first = tab.next("the tab, offline").single()
        assertEquals("Try Again", first.description.title)
        assertTrue(first.isBrowsable)
        assertFalse(first.isPlayable)

        // Still no coverage: another go, under a new ID so the car loads it
        val second = subscribe(first.mediaId!!).next("trying again, offline").single()
        assertEquals("Try Again", second.description.title)
        assertNotEquals(first.mediaId, second.mediaId)

        findCoverage()
        val mixes = subscribe(second.mediaId!!).next("trying again, online")
        assertEquals(MediaItems.SHUFFLE_ID, mixes.first().mediaId)
        assertTrue("expected the playlist, got ${mixes.size}", mixes.size > 100)

        // Going back, the tab has them too
        var behind = tab.next("the tab's update")
        while (behind.size == 1) behind = tab.next("the tab's update")
        assertEquals(mixes.map { it.mediaId }, behind.map { it.mediaId })
    }

    private fun subscribe(parentId: String): Channel<List<MediaBrowserCompat.MediaItem>> {
        val lists = Channel<List<MediaBrowserCompat.MediaItem>>(Channel.UNLIMITED)
        main.post {
            car.subscribe(parentId, Bundle(), object : MediaBrowserCompat.SubscriptionCallback() {
                override fun onChildrenLoaded(parentId: String?, children: List<MediaBrowserCompat.MediaItem>?, options: Bundle?) { lists.trySend(children.orEmpty()) }
                override fun onError(parentId: String?, options: Bundle?) { lists.close(AssertionError("no children for $parentId")) }
            })
        }
        return lists
    }

    private suspend fun <T : Any> Channel<T>.next(what: String): T =
        withTimeoutOrNull(12_000) { receive() } ?: throw AssertionError("nothing loaded for $what")

    private suspend fun findCoverage() {
        airplaneMode(false)
        withTimeout(30_000) { while (!isOnline()) delay(200) }
    }

    private fun isOnline() = runCatching { InetAddress.getByName("dj.olliekav.com") }.isSuccess

    private fun airplaneMode(on: Boolean) {
        val command = "cmd connectivity airplane-mode ${if (on) "enable" else "disable"}"
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    }
}
