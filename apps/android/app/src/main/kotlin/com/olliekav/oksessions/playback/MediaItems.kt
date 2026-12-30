package com.olliekav.oksessions.playback

import android.content.ContentResolver
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import com.olliekav.oksessions.BuildConfig
import com.olliekav.oksessions.core.Mix

/** Media IDs and stream URIs for mixes, shared by the UI, the service and Android Auto. */
object MediaItems {
    const val ROOT_ID = "root"
    const val MIXES_ID = "mixes"
    /** Plays every mix in a random order, from Android Auto's list */
    const val SHUFFLE_ID = "shuffle"
    private const val MIX_PREFIX = "mix:"
    private const val RETRY_PREFIX = "retry:"

    /** Stream URIs carry the track URN; [StreamResolver] swaps them for a fresh signed URL at load time. */
    const val STREAM_SCHEME = "oksessions"

    fun id(mix: Mix) = "$MIX_PREFIX${mix.number}"

    fun number(mediaId: String): Int? = mediaId.removePrefix(MIX_PREFIX).takeIf { mediaId.startsWith(MIX_PREFIX) }?.toIntOrNull()

    /** Just the ID: what a controller sends, since the service fills in the rest. */
    fun request(mix: Mix): MediaItem = MediaItem.Builder().setMediaId(id(mix)).build()

    /** A playable item with its stream URI and metadata, built in the service. */
    fun playable(mix: Mix): MediaItem = MediaItem.Builder()
        .setMediaId(id(mix))
        .setUri(Uri.Builder().scheme(STREAM_SCHEME).authority("stream").appendQueryParameter("urn", mix.urn).build())
        .setMimeType(MimeTypes.APPLICATION_M3U8)
        .setMediaMetadata(metadata(mix))
        .build()

    val shuffleAll: MediaItem = MediaItem.Builder()
        .setMediaId(SHUFFLE_ID)
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle("Shuffle All").setDisplayTitle("Shuffle All").setSubtitle("Every mix, in a random order")
                .setIsBrowsable(false).setIsPlayable(true).setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST).build(),
        )
        .build()

    /**
     * Stands in for the mixes in Android Auto when they can't load. A folder, as cars open the player
     * for anything playable: opening it loads the mixes again and lists them. Each attempt has its own
     * ID, so failing again leads to a folder the car hasn't already loaded.
     */
    fun retry(attempt: Int): MediaItem = MediaItem.Builder()
        .setMediaId("$RETRY_PREFIX$attempt")
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle("Try Again").setDisplayTitle("Try Again").setSubtitle("Couldn't load the mixes")
                .setIsBrowsable(true).setIsPlayable(false).setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).build(),
        )
        .build()

    /** Which attempt a [retry] folder is; null for anything else. */
    fun retryAttempt(mediaId: String): Int? =
        mediaId.removePrefix(RETRY_PREFIX).takeIf { mediaId.startsWith(RETRY_PREFIX) }?.toIntOrNull()

    /** Served by [ArtworkProvider], so cars can load it; in the app, [ArtworkBitmapLoader] draws it directly. */
    const val ARTWORK_AUTHORITY = "${BuildConfig.APPLICATION_ID}.artwork"

    fun artworkUri(mix: Mix): Uri =
        Uri.Builder().scheme(ContentResolver.SCHEME_CONTENT).authority(ARTWORK_AUTHORITY).appendPath("${mix.number}").build()

    fun metadata(mix: Mix): MediaMetadata = MediaMetadata.Builder()
        .setTitle(mix.title)
        .setDisplayTitle(mix.title)
        .setArtist("O:K")
        .setSubtitle(mix.genre)
        .setGenre(mix.genre)
        .setDurationMs(mix.durationMs)
        // Drawn only when something shows it (see ArtworkBitmapLoader), not for every queued mix
        .setArtworkUri(artworkUri(mix))
        .setIsBrowsable(false)
        .setIsPlayable(true)
        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
        .build()
}
