package com.ssingaram.radiotuner.service

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import com.ssingaram.radiotuner.data.Station
import com.ssingaram.radiotuner.data.Track

fun Station.toItem(): MediaItem = MediaItem.Builder()
    .setMediaId(mediaId).setUri(url)
    .apply { if (hls) setMimeType(MimeTypes.APPLICATION_M3U8) }
    .setMediaMetadata(
        MediaMetadata.Builder().setTitle(name).setStation(name).setSubtitle(details).setArtist(country.ifBlank { null })
            .setArtworkUri(icon.takeIf { it.startsWith("http") }?.let(Uri::parse))
            .setIsPlayable(true).setIsBrowsable(false).setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION).build(),
    ).build()

fun Track.toItem(): MediaItem = MediaItem.Builder()
    .setMediaId(mediaId).setUri(uri)
    .setMediaMetadata(
        MediaMetadata.Builder().setTitle(title).setArtist(artist.ifBlank { null }).setAlbumTitle(album.ifBlank { null })
            .setArtworkUri(artwork).setDurationMs(durationMs.takeIf { it > 0 })
            .setIsPlayable(true).setIsBrowsable(false).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC).build(),
    ).build()

fun folder(id: String, title: String, type: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED): MediaItem = MediaItem.Builder()
    .setMediaId(id)
    .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false).setMediaType(type).build())
    .build()

val MediaItem?.isStation get() = this?.mediaId?.startsWith("st:") == true
val MediaItem?.stationId get() = this?.mediaId?.takeIf { it.startsWith("st:") }?.removePrefix("st:")
