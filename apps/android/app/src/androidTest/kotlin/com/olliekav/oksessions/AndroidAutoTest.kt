package com.olliekav.oksessions

import android.content.ComponentName
import android.content.ContentResolver
import android.graphics.BitmapFactory
import androidx.media3.common.Player
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.olliekav.oksessions.core.Order
import com.olliekav.oksessions.playback.ArtworkBitmapLoader
import com.olliekav.oksessions.playback.MediaItems
import com.olliekav.oksessions.playback.PlaybackService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Talks to [PlaybackService] the way Android Auto does: browse the root, list the mixes, play one.
 * Runs against the live API.
 */
@RunWith(AndroidJUnit4::class)
class AndroidAutoTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val service = ComponentName(context, PlaybackService::class.java)
    private lateinit var browser: MediaBrowser

    @Before fun connect() = runBlocking(Dispatchers.Main) {
        (context.applicationContext as OKSessionsApp).library.setOrder(Order.Oldest)
        browser = MediaBrowser.Builder(context, SessionToken(context, service)).buildAsync().await()
    }

    @After fun disconnect() = runBlocking(Dispatchers.Main) {
        browser.stop()
        browser.release()
    }

    @Test fun browsesTheMixesAndPlaysOne() = runBlocking(Dispatchers.Main) {
        val root = browser.getLibraryRoot(null).await()
        assertEquals(LibraryResult.RESULT_SUCCESS, root.resultCode)
        assertEquals(MediaItems.ROOT_ID, root.value!!.mediaId)
        assertTrue(root.value!!.mediaMetadata.isBrowsable == true)

        // Cars show the root's children as tabs, and only browsable ones
        val tabs = browser.getChildren(MediaItems.ROOT_ID, 0, 100, null).await().value!!
        assertEquals(listOf(MediaItems.MIXES_ID), tabs.map { it.mediaId })
        assertTrue(tabs.single().mediaMetadata.isBrowsable == true)

        val page = browser.getChildren(MediaItems.MIXES_ID, 0, 500, null).await()
        assertEquals(LibraryResult.RESULT_SUCCESS, page.resultCode)
        val items = page.value!!
        // Shuffle All first, then the mixes
        assertEquals(MediaItems.SHUFFLE_ID, items.first().mediaId)
        assertTrue(items.first().mediaMetadata.isPlayable == true)
        val mixes = items.drop(1)
        assertTrue("expected the playlist, got ${mixes.size}", mixes.size > 100)
        assertEquals("OK Sessions #1", mixes.first().mediaMetadata.title)
        assertTrue(mixes.all { it.mediaMetadata.isPlayable == true && it.mediaMetadata.artworkUri != null })

        // Cars load artwork themselves, through ArtworkProvider
        val artwork = mixes.first().mediaMetadata.artworkUri!!
        assertEquals(ContentResolver.SCHEME_CONTENT, artwork.scheme)
        val bitmap = withContext(Dispatchers.IO) {
            context.contentResolver.openInputStream(artwork)!!.use(BitmapFactory::decodeStream)
        }
        assertEquals(ArtworkBitmapLoader.SIZE, bitmap.width)

        // Paging, as Auto asks for big lists in pages; unpaged requests come in as Int.MAX_VALUE
        val second = browser.getChildren(MediaItems.MIXES_ID, 1, 10, null).await().value!!
        assertEquals(items.subList(10, 20).map { it.mediaId }, second.map { it.mediaId })
        assertEquals(items.size, browser.getChildren(MediaItems.MIXES_ID, 0, Int.MAX_VALUE, null).await().value!!.size)
        assertTrue(browser.getChildren(MediaItems.MIXES_ID, 1, Int.MAX_VALUE, null).await().value!!.isEmpty())

        // Picking a mix queues the playlist from there and plays it
        browser.setMediaItem(mixes[1])
        browser.prepare()
        browser.play()
        withTimeout(30_000) {
            while (!browser.isPlaying) withContext(Dispatchers.Main) { delay(250) }
        }
        assertEquals(mixes[1].mediaId, browser.currentMediaItem?.mediaId)
        assertEquals(mixes.size, browser.mediaItemCount)
        assertTrue(browser.hasNextMediaItem())
        assertEquals(Player.STATE_READY, browser.playbackState)
    }

    @Test fun searchesAndSorts() = runBlocking(Dispatchers.Main) {
        assertEquals(LibraryResult.RESULT_SUCCESS, browser.search("#1", null).await().resultCode)
        val results = browser.getSearchResult("#1", 0, 100, null).await().value!!
        assertEquals("OK Sessions #1", results.first().mediaMetadata.title)
        assertTrue(results.all { it.mediaMetadata.title!!.startsWith("OK Sessions #1") })

        (context.applicationContext as OKSessionsApp).library.setOrder(Order.Newest)
        val latest = browser.getChildren(MediaItems.MIXES_ID, 0, 3, null).await().value!!.drop(1)
        val numbers = latest.map { MediaItems.number(it.mediaId)!! }
        assertEquals(numbers.sortedDescending(), numbers)
        assertTrue(numbers.first() > 100)
    }

    @Test fun shufflesAll() = runBlocking(Dispatchers.Main) {
        val shuffle = browser.getChildren(MediaItems.MIXES_ID, 0, 1, null).await().value!!.single()
        browser.setMediaItem(shuffle)
        browser.prepare()
        withTimeout(30_000) {
            while (browser.mediaItemCount <= 1) withContext(Dispatchers.Main) { delay(250) }
        }
        assertTrue(browser.shuffleModeEnabled)
        assertTrue(browser.mediaItemCount > 100)
        browser.shuffleModeEnabled = false
    }
}
