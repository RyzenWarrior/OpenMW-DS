package android.media

import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import javax.sound.sampled.FloatControl
import kotlin.math.log10

/**
 * Desktop stand-in for android.media.SoundPool, for the companion's short synthesized UI cues.
 * Sounds are decoded once; each play opens a Java Sound clip on a background thread so the UI
 * never waits on the audio device. Any audio failure is silent, as on Android.
 */
class SoundPool private constructor(private val maxStreams: Int) {
    private class Sample(val format: AudioFormat, val data: ByteArray)

    private val samples = ConcurrentHashMap<Int, Sample>()
    private val nextId = AtomicInteger(1)
    private val active = AtomicInteger(0)
    private val player = Executors.newSingleThreadExecutor { r ->
        Thread(r, "soundpool").apply { isDaemon = true }
    }
    @Volatile private var broken = false

    fun load(path: String, priority: Int): Int = runCatching {
        AudioSystem.getAudioInputStream(File(path)).use { s ->
            val id = nextId.getAndIncrement()
            samples[id] = Sample(s.format, s.readAllBytes())
            id
        }
    }.getOrDefault(0)

    fun play(soundID: Int, leftVolume: Float, rightVolume: Float, priority: Int, loop: Int, rate: Float): Int {
        val s = samples[soundID] ?: return 0
        if (broken || active.get() >= maxStreams) return 0
        active.incrementAndGet()
        player.execute {
            try {
                val clip: Clip = AudioSystem.getClip()
                val frames = s.data.size / s.format.frameSize.coerceAtLeast(1)
                clip.open(AudioInputStream(ByteArrayInputStream(s.data), s.format, frames.toLong()))
                val vol = maxOf(leftVolume, rightVolume).coerceIn(0.0001f, 1f)
                (clip.getControl(FloatControl.Type.MASTER_GAIN) as? FloatControl)?.let { c ->
                    c.value = (20f * log10(vol)).coerceIn(c.minimum, c.maximum)
                }
                clip.addLineListener { e ->
                    if (e.type == javax.sound.sampled.LineEvent.Type.STOP) {
                        clip.close()
                        active.decrementAndGet()
                    }
                }
                clip.start()
            } catch (t: Throwable) {
                active.decrementAndGet()
                if (!broken) android.util.Log.w("SoundPool", "UI sounds off: ${t.message}")
                broken = true
            }
        }
        return soundID
    }

    fun release() {
        player.shutdownNow()
        samples.clear()
    }

    class Builder {
        private var maxStreams = 1
        fun setMaxStreams(maxStreams: Int) = apply { this.maxStreams = maxStreams }
        fun setAudioAttributes(attributes: AudioAttributes) = this
        fun build() = SoundPool(maxStreams)
    }
}

/** Desktop stand-in for android.media.AudioAttributes; the values only matter on Android. */
class AudioAttributes private constructor() {
    class Builder {
        fun setUsage(usage: Int) = this
        fun setContentType(contentType: Int) = this
        fun build() = AudioAttributes()
    }

    companion object {
        const val USAGE_GAME = 14
        const val CONTENT_TYPE_SONIFICATION = 4
    }
}
