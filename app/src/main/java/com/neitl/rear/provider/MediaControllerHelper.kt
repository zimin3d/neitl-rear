package com.neitl.rear.provider

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import com.neitl.rear.service.RearNotificationListener

data class NowPlayingInfo(
    val packageName: String,
    val sourceName: String,
    val title: String,
    val artist: String,
    val isPlaying: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val albumArt: Bitmap?
)

object MediaControllerHelper {

    fun listenerComponent(context: Context): ComponentName =
        ComponentName(context.applicationContext, RearNotificationListener::class.java)

    fun hasNotificationAccess(context: Context): Boolean {
        val enabled = try {
            Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
        } catch (_: Throwable) {
            null
        } ?: return false
        val flat = listenerComponent(context).flattenToString()
        val shortFlat = listenerComponent(context).flattenToShortString()
        return enabled.split(':').any { entry ->
            val trimmed = entry.trim()
            trimmed.equals(flat, ignoreCase = true) ||
                trimmed.equals(shortFlat, ignoreCase = true) ||
                trimmed.contains("${context.packageName}/")
        }
    }

    fun getActiveControllers(context: Context): List<MediaController> {
        if (!hasNotificationAccess(context)) return emptyList()
        return try {
            val msm = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
                ?: return emptyList()
            msm.getActiveSessions(listenerComponent(context))
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun pickPrimaryController(controllers: List<MediaController>): MediaController? {
        if (controllers.isEmpty()) return null
        // 1. Actively playing session first
        controllers.firstOrNull { isControllerPlaying(it) }?.let { return it }
        // 2. Otherwise first session with a title
        controllers.firstOrNull {
            !it.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).isNullOrBlank()
        }?.let { return it }
        return controllers.firstOrNull()
    }

    fun isControllerPlaying(controller: MediaController): Boolean {
        val state = controller.playbackState?.state ?: return false
        return state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING
    }

    fun readNowPlaying(context: Context): NowPlayingInfo? {
        val controller = pickPrimaryController(getActiveControllers(context)) ?: return null
        return extractInfo(controller)
    }

    fun extractInfo(controller: MediaController): NowPlayingInfo {
        val meta = controller.metadata
        val pb = controller.playbackState
        val pkg = controller.packageName.orEmpty()
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)?.trim().orEmpty()
        val artist = (meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE))?.trim().orEmpty()
        val duration = (meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L).coerceAtLeast(0L)
        val rawPos = pb?.position ?: 0L
        val pos = if (pb != null && pb.state == PlaybackState.STATE_PLAYING && pb.lastPositionUpdateTime > 0L) {
            val delta = ((SystemClock.elapsedRealtime() - pb.lastPositionUpdateTime) * pb.playbackSpeed).toLong()
            (rawPos + delta).coerceAtLeast(0L)
        } else {
            rawPos.coerceAtLeast(0L)
        }.let { if (duration > 0L) it.coerceAtMost(duration) else it }

        val art = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)

        return NowPlayingInfo(
            packageName = pkg,
            sourceName = friendlyPlayerName(pkg),
            title = title.ifEmpty { "Без названия" },
            artist = artist,
            isPlaying = isControllerPlaying(controller),
            positionMs = pos,
            durationMs = duration,
            albumArt = art
        )
    }

    fun playPause(context: Context): Boolean {
        val controller = pickPrimaryController(getActiveControllers(context))
        if (controller != null) {
            return try {
                if (isControllerPlaying(controller)) {
                    controller.transportControls.pause()
                } else {
                    controller.transportControls.play()
                }
                true
            } catch (_: Throwable) {
                dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            }
        }
        return dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
    }

    fun next(context: Context): Boolean {
        val controller = pickPrimaryController(getActiveControllers(context))
        if (controller != null) {
            return try {
                controller.transportControls.skipToNext()
                true
            } catch (_: Throwable) {
                dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_NEXT)
            }
        }
        return dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_NEXT)
    }

    fun previous(context: Context): Boolean {
        val controller = pickPrimaryController(getActiveControllers(context))
        if (controller != null) {
            return try {
                controller.transportControls.skipToPrevious()
                true
            } catch (_: Throwable) {
                dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            }
        }
        return dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
    }

    fun dispatchMediaKey(context: Context, keyCode: Int): Boolean {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            val now = SystemClock.uptimeMillis()
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun getVolumePercent(context: Context): Int {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 0
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            ((cur * 100f) / max).toInt().coerceIn(0, 100)
        } catch (_: Throwable) {
            0
        }
    }

    fun adjustVolume(context: Context, deltaSteps: Int): Int {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 0
            val dir = when {
                deltaSteps > 0 -> AudioManager.ADJUST_RAISE
                deltaSteps < 0 -> AudioManager.ADJUST_LOWER
                else -> AudioManager.ADJUST_SAME
            }
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0)
            getVolumePercent(context)
        } catch (_: Throwable) {
            getVolumePercent(context)
        }
    }

    fun friendlyPlayerName(pkg: String?): String = when (pkg) {
        "ru.yandex.music" -> "Яндекс Музыка"
        "com.uma.musicvk", "com.vkontakte.android" -> "VK Музыка"
        "com.zvooq.openplay" -> "Звук"
        "com.spotify.music" -> "Spotify"
        "com.google.android.apps.youtube.music" -> "YouTube Music"
        "com.google.android.youtube" -> "YouTube"
        "org.videolan.vlc" -> "VLC"
        "com.mxtech.videoplayer.pro", "com.mxtech.videoplayer.ad" -> "MX Player"
        "org.telegram.messenger" -> "Telegram"
        "ru.kinopoisk" -> "Кинопоиск"
        "ru.rutube.app" -> "RUTUBE"
        null, "" -> "Медиа"
        else -> pkg.substringAfterLast('.').replaceFirstChar { it.uppercaseChar() }
    }

    fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, mins, secs)
        } else {
            "%d:%02d".format(mins, secs)
        }
    }
}
