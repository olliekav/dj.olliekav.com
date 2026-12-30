package com.olliekav.oksessions.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.olliekav.oksessions.MixLibrary
import com.olliekav.oksessions.OKSessionsApp
import com.olliekav.oksessions.core.MixApi
import com.olliekav.oksessions.core.search
import com.olliekav.oksessions.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch

/**
 * Plays the mixes in the background: ExoPlayer streaming SoundCloud's HLS, a media session for
 * the notification, lock screen and Bluetooth controls, and a browse tree for Android Auto.
 */
class PlaybackService : MediaLibraryService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val app get() = application as OKSessionsApp
    private var session: MediaLibrarySession? = null

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(HlsMediaSource.Factory(StreamResolver.factory(app.api, OkHttpDataSource.Factory(app.http))))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(SKIP_MS)
            .setSeekForwardIncrementMs(SKIP_MS)
            .build()
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaLibrarySession.Builder(this, player, Callback())
            .setSessionActivity(openApp)
            .setBitmapLoader(ArtworkBitmapLoader(app.library))
            .setMediaButtonPreferences(listOf(shuffleButton(player.shuffleModeEnabled)))
            .build()
        // Keep the shuffle button (Android Auto, the notification) showing whether it's on
        player.addListener(object : Player.Listener {
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                session?.setMediaButtonPreferences(listOf(shuffleButton(shuffleModeEnabled)))
            }
        })
        // When mixes that couldn't load arrive (tried again in the car or the app), swap them in for Try Again
        scope.launch {
            app.library.state.first { it is MixLibrary.State.Failed }
            val mixes = app.library.mixes.first { it.isNotEmpty() }
            session?.notifyChildrenChanged(MediaItems.MIXES_ID, mixes.size + 1, null)
        }
    }

    /** Turns shuffle off when on, and on when off. */
    @OptIn(UnstableApi::class)
    private fun shuffleButton(on: Boolean) = CommandButton.Builder(if (on) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF)
        .setDisplayName(if (on) "Turn shuffle off" else "Shuffle")
        .setPlayerCommand(Player.COMMAND_SET_SHUFFLE_MODE, !on)
        .build()

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    /** Stop with the app when it's swiped away while paused; keep playing otherwise. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        scope.cancel()
        super.onDestroy()
    }

    private inner class Callback : MediaLibrarySession.Callback {
        private val root = folder(MediaItems.ROOT_ID, "O:K Sessions")

        /** Cars show the root's children as tabs and skip playable items there, so the mixes live in a folder. */
        private val mixesFolder = folder(MediaItems.MIXES_ID, "Mixes")

        private fun folder(id: String, title: String) = MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).build(),
            )
            .build()

        /**
         * Already complete, never a coroutine: for legacy browsers (Android Auto, Automotive) Media3
         * blocks the main thread in onGetRoot until this future is done, so a future that needs the
         * main thread to run deadlocks the app.
         */
        override fun onGetLibraryRoot(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(LibraryResult.ofItem(root, params))

        /**
         * The car's browse tree: one Mixes tab holding Shuffle All, then every mix, latest or oldest first;
         * or Try Again if they can't load, which holds the same once they do.
         */
        override fun onGetChildren(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String,
            page: Int, pageSize: Int, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val attempt = MediaItems.retryAttempt(parentId)
            return when {
                parentId == MediaItems.ROOT_ID -> Futures.immediateFuture(LibraryResult.ofItemList(listOf(mixesFolder), params))
                parentId == MediaItems.MIXES_ID || attempt != null -> scope.future {
                    val mixes = app.library.ensureLoaded()
                    val items = when {
                        mixes.isNotEmpty() -> listOf(MediaItems.shuffleAll) + mixes.map(MediaItems::playable)
                        app.library.state.value is MixLibrary.State.Failed -> listOf(MediaItems.retry((attempt ?: 0) + 1))
                        else -> emptyList()
                    }
                    LibraryResult.ofItemList(items.page(page, pageSize), params)
                }
                else -> Futures.immediateFuture(LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE))
            }
        }

        /** Search from the car (typed when parked, or by voice): the matching mixes, latest or oldest first. */
        override fun onSearch(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> = scope.future {
            val count = search(app.library.ensureLoaded(), query, app.library.order.value).size
            session.notifySearchResultChanged(browser, query, count, params)
            LibraryResult.ofVoid()
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String,
            page: Int, pageSize: Int, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            val results = search(app.library.ensureLoaded(), query, app.library.order.value).map(MediaItems::playable)
            LibraryResult.ofItemList(results.page(page, pageSize), params)
        }

        override fun onGetItem(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = scope.future {
            // Media3 looks a folder up here before letting a car subscribe to changes in it
            if (mediaId == MediaItems.MIXES_ID) return@future LibraryResult.ofItem(mixesFolder, null)
            app.library.ensureLoaded()
            MediaItems.number(mediaId)?.let(app.library::mix)?.let { LibraryResult.ofItem(MediaItems.playable(it), null) }
                ?: LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
        }

        /**
         * Controllers (the app, Android Auto) send only media IDs. Picking one mix queues the whole
         * playlist in the list's order from there, so next, previous and auto-advance work everywhere.
         * Shuffle All does the same from a random mix with shuffle on; a voice search ("play house
         * on O:K Sessions") from its first match.
         */
        override fun onSetMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long,
        ): ListenableFuture<MediaItemsWithStartPosition> = scope.future {
            val mixes = app.library.ensureLoaded()
            val queue = mixes.map(MediaItems::playable)
            val single = mediaItems.singleOrNull()
            val requested = mediaItems.mapNotNull { item -> MediaItems.number(item.mediaId)?.let(app.library::mix) }
            val searchQuery = single?.requestMetadata?.searchQuery
            when {
                single?.mediaId == MediaItems.SHUFFLE_ID && mixes.isNotEmpty() -> {
                    mediaSession.player.shuffleModeEnabled = true
                    MediaItemsWithStartPosition(queue, mixes.indices.random(), 0)
                }
                requested.isEmpty() && searchQuery != null -> {
                    val match = search(mixes, searchQuery, app.library.order.value).firstOrNull()
                    MediaItemsWithStartPosition(queue, match?.let { found -> mixes.indexOfFirst { it.number == found.number } } ?: 0, 0)
                }
                requested.size == 1 -> {
                    val start = mixes.indexOfFirst { it.number == requested.single().number }
                    MediaItemsWithStartPosition(queue, start, startPositionMs)
                }
                else -> {
                    MediaItemsWithStartPosition(requested.map(MediaItems::playable), startIndex.coerceAtLeast(0), startPositionMs)
                }
            }
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = scope.future {
            app.library.ensureLoaded()
            mediaItems.mapNotNull { item -> MediaItems.number(item.mediaId)?.let(app.library::mix)?.let(MediaItems::playable) }
                .toMutableList()
        }
    }

    companion object {
        const val SKIP_MS = 15_000L
    }
}

/** One page of a list; long maths, as unpaged requests come in as pageSize = Int.MAX_VALUE. */
private fun <T> List<T>.page(page: Int, pageSize: Int): List<T> {
    val from = (page.toLong() * pageSize).coerceIn(0, size.toLong()).toInt()
    val to = (from.toLong() + pageSize).coerceAtMost(size.toLong()).toInt()
    return subList(from, to)
}

/**
 * Swaps `oksessions://stream?urn=…` for a fresh signed HLS URL from /api/stream when the player
 * loads it, so stream URLs (which expire, and count towards SoundCloud's daily limit) are only
 * requested for mixes that actually play. The playlists' segment URLs are absolute.
 */
object StreamResolver {
    fun factory(api: MixApi, upstream: OkHttpDataSource.Factory) = ResolvingDataSource.Factory(upstream) { spec: DataSpec ->
        val uri = spec.uri
        if (uri.scheme != MediaItems.STREAM_SCHEME) return@Factory spec
        val urn = uri.getQueryParameter("urn") ?: return@Factory spec
        spec.withUri(android.net.Uri.parse(api.streamBlocking(urn).url))
    }
}
