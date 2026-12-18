package com.shiyam.jarvis

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** Shared timing so the picture (HoloSuitView) and the sound (SuitSound) stay in sync. */
object SuitTimeline {
    const val PIECES = 20
    const val STEP = 0.3f          // seconds between one piece starting and the next
    const val FLIGHT = 0.9f        // seconds each piece takes to fly in
    const val POWER_START = (PIECES - 1) * STEP + FLIGHT
    const val POWER_DUR = 1.3f
    const val TOTAL = POWER_START + POWER_DUR   // moment of the power-up boom
}

/**
 * Sound effects for the assembly animation, synthesized in code (no audio files needed):
 * a rising energy hum, a whoosh as each piece flies in, a metallic snap as it locks on,
 * a rising power-up sweep, then a deep boom with a soft chime.
 */
object SuitSound {
    private const val RATE = 22050

    @Volatile private var cache: ShortArray? = null
    @Volatile private var track: AudioTrack? = null

    /** Builds the sound once (a few hundred milliseconds); call from a background thread. */
    @Synchronized
    fun warm() {
        if (cache == null) cache = synth()
    }

    @Synchronized
    fun play() {
        try {
            stop()
            val data = cache ?: synth().also { cache = it }
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(data.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            t.write(data, 0, data.size)
            t.play()
            track = t
        } catch (e: Exception) {
            track = null
        }
    }

    @Synchronized
    fun stop() {
        val t = track ?: return
        track = null
        try { t.stop() } catch (e: Exception) { /* already stopped */ }
        try { t.release() } catch (e: Exception) { /* already released */ }
    }

    private fun synth(): ShortArray {
        val total = SuitTimeline.TOTAL
        val n = ((total + 2.2f) * RATE).toInt()
        val buf = FloatArray(n)
        val rnd = Random(11)
        val twoPi = 2.0 * PI

        // 1. Energy hum that swells as the suit comes together.
        var p1 = 0.0
        var p2 = 0.0
        for (i in 0 until n) {
            val t = i / RATE.toFloat()
            val swell = min(1f, t / total)
            val f = 48.0 + 70.0 * swell * swell
            p1 += twoPi * f / RATE
            p2 += twoPi * f * 2.01 / RATE
            val tail = if (t > total) exp(-(t - total) * 1.4f) else 1f
            val amp = (0.05f + 0.16f * swell) * tail
            buf[i] += amp * (sin(p1).toFloat() + 0.4f * sin(p2).toFloat())
        }

        // 2. For every piece: a whoosh while it flies in, then a metallic snap when it locks on.
        for (k in 0 until SuitTimeline.PIECES) {
            val start = k * SuitTimeline.STEP
            val land = start + SuitTimeline.FLIGHT
            val s0 = (start * RATE).toInt()
            val s1 = min(n, (land * RATE).toInt())
            val span = max(1, s1 - s0)
            var lp = 0f
            for (i in s0 until s1) {
                val x = (i - s0).toFloat() / span
                val a = 0.04f + 0.5f * x * x               // filter opens up as the piece arrives
                lp += a * ((rnd.nextFloat() * 2f - 1f) - lp)
                buf[i] += lp * sin(PI.toFloat() * x) * 1.6f
            }
            val pitch = 820.0 + 150.0 * (k % 5)
            val len = (0.3f * RATE).toInt()
            for (j in 0 until len) {
                val idx = s1 + j
                if (idx >= n) break
                val tt = j / RATE.toFloat()
                val noise = (rnd.nextFloat() * 2f - 1f) * exp(-tt * 80f) * 0.45f
                val ping = sin(twoPi * pitch * tt).toFloat() * 0.28f * exp(-tt * 20f) +
                    sin(twoPi * pitch * 2.76 * tt).toFloat() * 0.14f * exp(-tt * 34f)
                val thump = sin(twoPi * 95.0 * tt).toFloat() * 0.4f * exp(-tt * 26f)
                buf[idx] += noise + ping + thump
            }
        }

        // 3. Rising power-up sweep (about 180 Hz up to 2 kHz) while the scan line climbs the suit.
        val ps = (SuitTimeline.POWER_START * RATE).toInt()
        val pe = min(n, (total * RATE).toInt())
        var ph = 0.0
        for (i in ps until pe) {
            val x = (i - ps).toFloat() / max(1, pe - ps)
            val f = 180.0 * Math.pow(11.0, x.toDouble())
            ph += twoPi * f / RATE
            buf[i] += (sin(ph).toFloat() + 0.5f * sin(ph * 2.0).toFloat()) * 0.22f * x
        }

        // 4. Deep boom at the moment of power-up, with a soft three-note chime ringing out.
        var bp = 0.0
        for (j in 0 until (n - pe)) {
            val idx = pe + j
            val tt = j / RATE.toFloat()
            if (tt < 2f) {
                val f = 38.0 + 90.0 * exp(-tt * 6f)
                bp += twoPi * f / RATE
                buf[idx] += sin(bp).toFloat() * 0.7f * exp(-tt * 2.6f) +
                    (rnd.nextFloat() * 2f - 1f) * exp(-tt * 18f) * 0.3f
            }
            val chime = sin(twoPi * 880.0 * tt) + sin(twoPi * 1320.0 * tt) + sin(twoPi * 1760.0 * tt)
            buf[idx] += chime.toFloat() * 0.05f * exp(-tt * 1.6f)
        }

        // Normalise, fade out the very end, convert to 16-bit.
        var peak = 0f
        for (v in buf) peak = max(peak, abs(v))
        val gain = if (peak > 0f) 0.9f / peak else 1f
        val fade = (0.4f * RATE).toInt()
        val out = ShortArray(n)
        for (i in 0 until n) {
            val f = if (i > n - fade) (n - i).toFloat() / fade else 1f
            out[i] = (buf[i] * gain * f * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }
}
