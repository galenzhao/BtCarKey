package com.simoneluconi.btcarkey.smart

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.simoneluconi.btcarkey.EventLog
import java.util.Locale

/** A volume slider speech can follow. Ring and notification stay quiet in vibrate or silent mode. */
internal enum class VoiceRoute { MEDIA, ALARM, RING, NOTIFICATION, ASSISTANT }

internal data class StreamLevel(val route: VoiceRoute, val volume: Int, val max: Int)

/**
 * The slider that is furthest up, compared as a fraction because the sliders don't share a scale.
 * Ring and notification are left out when the ringer itself is silent. A tie prefers alarm, then
 * the assistant. Everything at zero still uses the alarm, so a phrase is attempted.
 */
internal fun loudestRoute(levels: List<StreamLevel>, ringerAudible: Boolean): VoiceRoute {
    val best = levels
        .filter { it.volume > 0 && it.max > 0 }
        .filter { ringerAudible || (it.route != VoiceRoute.RING && it.route != VoiceRoute.NOTIFICATION) }
        .maxWithOrNull(compareBy<StreamLevel> { it.volume.toFloat() / it.max }.thenBy { routeRank(it.route) })
    return best?.route ?: VoiceRoute.ALARM
}

private fun routeRank(route: VoiceRoute): Int = when (route) {
    VoiceRoute.ALARM -> 4
    VoiceRoute.ASSISTANT -> 3
    VoiceRoute.MEDIA -> 2
    VoiceRoute.RING -> 1
    VoiceRoute.NOTIFICATION -> 0
}

/**
 * Speaks a comfort-entry result out loud. The engine stays for the process, so the phrase is not
 * cut off when the visit ends. The phrase follows whichever of the media, ring, notification,
 * alarm and assistant volumes is highest.
 */
object ComfortVoice {
    private const val UTTERANCE = "comfort"

    private val media = attributes(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
    private val alarm = attributes(AudioAttributes.USAGE_ALARM)
    private val ring = attributes(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
    private val notification = attributes(AudioAttributes.USAGE_NOTIFICATION)
    private val assistant = attributes(AudioAttributes.USAGE_ASSISTANT)

    private val gate = Any()
    private var engine: TextToSpeech? = null
    private var ready = false
    private var pending: String? = null
    private var focus: AudioFocusRequest? = null
    private var reportedMissing = false

    /** Starts the engine early, so the first phrase is not waiting on it. */
    fun prepare(context: Context) {
        synchronized(gate) { start(context.applicationContext) }
    }

    fun speak(context: Context, text: String) {
        val app = context.applicationContext
        val now = synchronized(gate) {
            pending = text
            start(app)
            ready
        }
        if (now) say(app)
    }

    private fun start(context: Context): TextToSpeech {
        engine?.let { return it }
        return TextToSpeech(context) { status -> onReady(context, status) }.also { engine = it }
    }

    private fun onReady(context: Context, status: Int) {
        val go = synchronized(gate) {
            val tts = engine ?: return
            if (status != TextToSpeech.SUCCESS) {
                if (!reportedMissing) {
                    reportedMissing = true
                    EventLog.log("Smart: voice unavailable")
                }
                pending = null
                return
            }
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) = abandon(context)
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) = abandon(context)
            })
            val language = tts.setLanguage(Locale.getDefault())
            if (language == TextToSpeech.LANG_MISSING_DATA || language == TextToSpeech.LANG_NOT_SUPPORTED) {
                EventLog.log("Smart: voice has no speech data for ${Locale.getDefault().toLanguageTag()}")
            }
            ready = true
            pending != null
        }
        if (go) say(context)
    }

    private fun say(context: Context) {
        val (tts, text, heardAs) = synchronized(gate) {
            val phrase = pending
            val tts = engine
            if (phrase == null || tts == null || !ready) return
            pending = null
            val heardAs = attributes(context)
            tts.setAudioAttributes(heardAs)
            Triple(tts, phrase, heardAs)
        }
        requestFocus(context, heardAs)
        val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f) }
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, UTTERANCE) == TextToSpeech.ERROR) {
            EventLog.log("Smart: voice didn't start")
            abandon(context)
        }
    }

    /** Whichever slider is furthest up, among the ones that will actually make a sound right now. */
    private fun attributes(context: Context): AudioAttributes {
        val audio = context.getSystemService(AudioManager::class.java)
        val levels = listOf(
            level(audio, VoiceRoute.MEDIA, AudioManager.STREAM_MUSIC),
            level(audio, VoiceRoute.ALARM, AudioManager.STREAM_ALARM),
            level(audio, VoiceRoute.RING, AudioManager.STREAM_RING),
            level(audio, VoiceRoute.NOTIFICATION, AudioManager.STREAM_NOTIFICATION),
            level(audio, VoiceRoute.ASSISTANT, AudioManager.STREAM_ASSISTANT),
        )
        return when (loudestRoute(levels, audio.ringerMode == AudioManager.RINGER_MODE_NORMAL)) {
            VoiceRoute.MEDIA -> media
            VoiceRoute.ALARM -> alarm
            VoiceRoute.RING -> ring
            VoiceRoute.NOTIFICATION -> notification
            VoiceRoute.ASSISTANT -> assistant
        }
    }

    private fun level(audio: AudioManager, route: VoiceRoute, stream: Int) =
        StreamLevel(route, audio.getStreamVolume(stream), audio.getStreamMaxVolume(stream))

    private fun attributes(usage: Int): AudioAttributes =
        AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    private fun requestFocus(context: Context, attributes: AudioAttributes) {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .build()
        synchronized(gate) { focus = request }
        context.getSystemService(AudioManager::class.java).requestAudioFocus(request)
    }

    private fun abandon(context: Context) {
        val request = synchronized(gate) { focus.also { focus = null } } ?: return
        context.getSystemService(AudioManager::class.java).abandonAudioFocusRequest(request)
    }
}
