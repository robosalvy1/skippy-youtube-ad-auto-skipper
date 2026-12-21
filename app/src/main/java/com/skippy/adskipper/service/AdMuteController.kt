package com.skippy.adskipper.service

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.skippy.adskipper.engine.AdAudioController

/**
 * Safely mutes STREAM_MUSIC during YouTube ads when enabled, and guarantees
 * restoration of audio when the ad ends or when the service stops.
 */
class AdMuteController(context: Context) : AdAudioController {

    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var mutedBySkippy = false
    private var pendingUnmuteRunnable: Runnable? = null

    override val isMuted: Boolean
        get() = mutedBySkippy

    override fun onAdStateChanged(isAdPlaying: Boolean, featureEnabled: Boolean) {
        if (!featureEnabled) {
            restoreImmediately()
            return
        }

        if (isAdPlaying) {
            cancelPendingUnmute()
            muteIfNeeded()
        } else if (mutedBySkippy) {
            scheduleUnmute()
        }
    }

    override fun restoreImmediately() {
        cancelPendingUnmute()
        if (mutedBySkippy) {
            runCatching {
                audioManager.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_UNMUTE,
                    0
                )
            }
            mutedBySkippy = false
        }
    }

    private fun muteIfNeeded() {
        if (mutedBySkippy) return
        val alreadyMuted = runCatching {
            audioManager.isStreamMute(AudioManager.STREAM_MUSIC)
        }.getOrDefault(false)

        if (!alreadyMuted) {
            runCatching {
                audioManager.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_MUTE,
                    0
                )
                mutedBySkippy = true
            }
        }
    }

    private fun scheduleUnmute() {
        if (pendingUnmuteRunnable != null) return
        val runnable = Runnable {
            pendingUnmuteRunnable = null
            restoreImmediately()
        }
        pendingUnmuteRunnable = runnable
        mainHandler.postDelayed(runnable, UNMUTE_DELAY_MS)
    }

    private fun cancelPendingUnmute() {
        pendingUnmuteRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingUnmuteRunnable = null
    }

    companion object {
        // Brief grace period avoids audio flicker between back-to-back ads.
        private const val UNMUTE_DELAY_MS = 550L
    }
}
