package com.olliekav.oksessions

import android.content.ComponentName
import android.media.browse.MediaBrowser as LegacyBrowser
import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.olliekav.oksessions.playback.MediaItems
import com.olliekav.oksessions.playback.PlaybackService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Kept apart from [AndroidAutoTest] so nothing here waits on the main thread, the one this guards. */
@RunWith(AndroidJUnit4::class)
class AndroidAutoLegacyBrowserTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val service = ComponentName(context, PlaybackService::class.java)

    /**
     * Android Auto and Automotive connect with the platform's legacy MediaBrowser, for which Media3
     * blocks the main thread in onGetRoot. A root that needs the main thread to resolve hangs the
     * app there (Play rejected 1.1 for it), so this connects and browses the same way. It waits on
     * the test thread and only posts to the main thread, so a hang fails the test rather than
     * freezing it.
     */
    @Test fun legacyBrowserConnectsAndListsTheMixes() = runBlocking {
        val main = Handler(Looper.getMainLooper())
        val connected = CompletableDeferred<Unit>()
        lateinit var legacy: LegacyBrowser
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            legacy = LegacyBrowser(context, service, object : LegacyBrowser.ConnectionCallback() {
                override fun onConnected() { connected.complete(Unit) }
                override fun onConnectionFailed() { connected.completeExceptionally(AssertionError("connection failed")) }
            }, null)
            legacy.connect()
        }
        try {
            withTimeout(5_000) { connected.await() }
            assertEquals(MediaItems.ROOT_ID, legacy.root)
            val tabs = legacy.children(main, MediaItems.ROOT_ID)
            assertEquals(listOf(MediaItems.MIXES_ID), tabs.map { it.mediaId })
            assertTrue(tabs.single().isBrowsable)
            val mixes = legacy.children(main, MediaItems.MIXES_ID)
            assertTrue("expected the playlist, got ${mixes.size}", mixes.size > 100)
            assertTrue(mixes.all { it.isPlayable })
        } finally {
            main.post { legacy.disconnect() }
        }
    }

    private suspend fun LegacyBrowser.children(main: Handler, parentId: String): List<LegacyBrowser.MediaItem> {
        val result = CompletableDeferred<List<LegacyBrowser.MediaItem>>()
        main.post {
            subscribe(parentId, object : LegacyBrowser.SubscriptionCallback() {
                override fun onChildrenLoaded(parentId: String, children: List<LegacyBrowser.MediaItem>) { result.complete(children) }
                override fun onError(parentId: String) { result.completeExceptionally(AssertionError("no children for $parentId")) }
            })
        }
        return try { withTimeout(30_000) { result.await() } } finally { main.post { unsubscribe(parentId) } }
    }
}
