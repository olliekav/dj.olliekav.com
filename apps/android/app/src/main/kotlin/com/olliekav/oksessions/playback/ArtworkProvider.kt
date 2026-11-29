package com.olliekav.oksessions.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.olliekav.oksessions.OKSessionsApp
import com.olliekav.oksessions.ui.ArtworkRenderer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileNotFoundException

/**
 * Serves a mix's artwork as a PNG at `content://<app id>.artwork/<number>`, for Android Auto and
 * Automotive, which draw artwork in their own process and can't use [ArtworkBitmapLoader].
 * Rendered once per mix and colours into the cache. Exported and read-only: it's only artwork.
 */
class ArtworkProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Artwork is read-only")
        val app = context!!.applicationContext as OKSessionsApp
        val number = uri.lastPathSegment?.toIntOrNull() ?: throw FileNotFoundException("No artwork for $uri")
        // Binder thread, not main: a car can ask before the app has loaded the mixes
        val mix = app.library.mix(number) ?: runBlocking { app.library.ensureLoaded() }.firstOrNull { it.number == number }
            ?: throw FileNotFoundException("No mix #$number")
        val dir = File(context!!.cacheDir, "artwork").apply { mkdirs() }
        // Keyed by the colours too, so a re-coloured mix gets fresh artwork
        val file = File(dir, "${mix.number}-${mix.theme.hashCode().toUInt()}.png")
        if (!file.exists()) {
            val tmp = File.createTempFile("artwork", ".png", dir)
            tmp.outputStream().use { ArtworkRenderer.bitmap(mix, ArtworkBitmapLoader.SIZE).compress(Bitmap.CompressFormat.PNG, 100, it) }
            tmp.renameTo(file)
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri) = "image/png"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
