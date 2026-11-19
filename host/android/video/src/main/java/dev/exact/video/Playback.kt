package dev.exact.video

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import dev.exact.canvas.ForegroundClaim
import dev.exact.canvas.ForegroundService
import dev.exact.canvas.ForegroundServices

/** Background players published to Android's media controls. Main thread. */
internal object Playback {
    private var nextClaim = 0

    fun claim(context: Context, play: () -> Unit, pause: () -> Unit): Claim? {
        val made = Claim(context.applicationContext, play, pause)
        if (made.start()) return made
        made.release()
        return null
    }

    class Claim internal constructor(context: Context, play: () -> Unit, private val pause: () -> Unit) {
        private val application = context
        private val appName = context.applicationInfo.loadLabel(context.packageManager).toString()
        private val session = MediaSession(context, "ExactPlayback")
        private val pauseAction = "dev.exact.video.PAUSE_PLAYBACK.${++nextClaim}"
        private val pauseIntent = PendingIntent.getService(context, 0,
            Intent(context, ForegroundService.Playback::class.java).setAction(pauseAction),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        private var service: ForegroundClaim? = null
        private var title = appName
        private var state = PlaybackState.STATE_BUFFERING
        private var released = false

        init {
            session.setCallback(object : MediaSession.Callback() {
                override fun onPlay() { if (!released) play() }
                override fun onPause() { if (!released) pause() }
                override fun onStop() { if (!released) pause() }
            }, Handler(Looper.getMainLooper()))
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            if (launch != null) session.setSessionActivity(PendingIntent.getActivity(
                context, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            publish()
        }

        internal fun start(): Boolean {
            val claim = ForegroundServices.playback(application, ::notification, pauseAction, pause) {
                release()
                pause()
            }
            if (released || claim == null) return false
            service = claim
            session.isActive = true
            return true
        }

        fun update(playing: Boolean, title: String? = null, buffering: Boolean = false) {
            if (released) return
            val nextTitle = title?.takeIf { it.isNotBlank() } ?: appName
            val nextState = when {
                playing -> PlaybackState.STATE_PLAYING
                buffering -> PlaybackState.STATE_BUFFERING
                else -> PlaybackState.STATE_PAUSED
            }
            if (state == nextState && this.title == nextTitle) return
            state = nextState
            this.title = nextTitle
            publish()
            service?.update(::notification)
        }

        fun release() {
            if (released) return
            released = true
            pauseIntent.cancel()
            service?.release()
            service = null
            session.release()
        }

        private fun publish() {
            session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).build())
            session.setPlaybackState(PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP)
                .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (state == PlaybackState.STATE_PLAYING) 1f else 0f)
                .build())
        }

        private fun notification(builder: Notification.Builder) {
            builder.setCategory(Notification.CATEGORY_TRANSPORT)
                .setContentTitle(title)
                .setShowWhen(false)
                .setUsesChronometer(false)
                .addAction(Notification.Action.Builder(
                    Icon.createWithResource("android", android.R.drawable.ic_media_pause),
                    "Pause", pauseIntent).build())
                .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0))
        }
    }
}
