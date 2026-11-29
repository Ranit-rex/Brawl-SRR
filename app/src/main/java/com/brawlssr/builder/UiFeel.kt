package com.brawlssr.builder

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Haptics and synthesized sound effects. The sounds are generated in code (short sine
 * blips with a soft envelope), so the app ships no audio files. Both can be switched off.
 */
object UiFeel {
    enum class Kind { TICK, SUCCESS, ERROR }

    private const val SAMPLE_RATE = 22050
    private val tracks = mutableMapOf<Kind, AudioTrack>()
    private var prefs: android.content.SharedPreferences? = null

    var hapticsOn: Boolean = true
        set(value) { field = value; prefs?.edit()?.putBoolean("haptics", value)?.apply() }
    var soundOn: Boolean = true
        set(value) { field = value; prefs?.edit()?.putBoolean("sound", value)?.apply() }

    /** Compact layout: everything is drawn slightly smaller so more fits on screen. */
    var compact by androidx.compose.runtime.mutableStateOf(true)
        private set

    fun applyCompact(value: Boolean) {
        compact = value
        prefs?.edit()?.putBoolean("compact", value)?.apply()
    }

    fun init(context: Context) {
        if (prefs != null) return
        prefs = context.applicationContext.getSharedPreferences("ui_feel", Context.MODE_PRIVATE)
        hapticsOn = prefs?.getBoolean("haptics", true) ?: true
        soundOn = prefs?.getBoolean("sound", true) ?: true
        compact = prefs?.getBoolean("compact", true) ?: true
    }

    fun tick(view: View) = fire(view, Kind.TICK)
    fun success(view: View) = fire(view, Kind.SUCCESS)
    fun error(view: View) = fire(view, Kind.ERROR)
    fun result(view: View, ok: Boolean) = if (ok) success(view) else error(view)

    private fun fire(view: View, kind: Kind) {
        if (hapticsOn) {
            val constant = when (kind) {
                Kind.TICK -> HapticFeedbackConstants.KEYBOARD_TAP
                Kind.SUCCESS -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS
                Kind.ERROR -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
            }
            view.performHapticFeedback(constant)
        }
        if (soundOn) play(kind)
    }

    private fun play(kind: Kind) {
        try {
            val track = tracks.getOrPut(kind) { build(kind) }
            track.stop()
            track.reloadStaticData()
            track.play()
        } catch (_: Exception) {
            tracks.remove(kind)
        }
    }

    private fun build(kind: Kind): AudioTrack {
        val samples = when (kind) {
            Kind.TICK -> tone(listOf(1800.0 to 0.022), 0.14)
            Kind.SUCCESS -> tone(listOf(660.0 to 0.07, 880.0 to 0.07, 1320.0 to 0.13), 0.22)
            Kind.ERROR -> tone(listOf(330.0 to 0.11, 220.0 to 0.18), 0.26)
        }
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(samples.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        track.write(samples, 0, samples.size)
        return track
    }

    /** Consecutive sine notes (frequency to seconds), each with a 4 ms attack and an exponential decay. */
    private fun tone(notes: List<Pair<Double, Double>>, volume: Double): ShortArray {
        val out = ArrayList<Short>()
        for ((frequency, seconds) in notes) {
            val count = (SAMPLE_RATE * seconds).toInt()
            for (i in 0 until count) {
                val t = i.toDouble() / SAMPLE_RATE
                val attack = minOf(1.0, t / 0.004)
                val decay = exp(-4.5 * t / seconds)
                out += (sin(2 * PI * frequency * t) * attack * decay * volume * Short.MAX_VALUE).toInt().toShort()
            }
        }
        return out.toShortArray()
    }
}
