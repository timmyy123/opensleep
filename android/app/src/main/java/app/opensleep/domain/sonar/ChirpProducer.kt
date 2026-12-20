package app.opensleep.domain.sonar

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ChirpProducer(context: Context, val sampleRate: Int) {
    private val context = context.applicationContext
    private val audioManager = this.context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val preferences = this.context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val restartsLeft = AtomicInteger(5)
    private var executor: ExecutorService? = null

    @Volatile
    private var playing = false

    @Volatile
    private var revertVolume = -1

    @Volatile
    var onSoundStarted: (() -> Unit)? = null

    companion object {
        private const val TAG = "ChirpProducer"
        private const val PREFERENCES = "sonar"
        private const val KEY_REVERT_VOLUME = "revert_volume"
        private const val STREAM = AudioManager.STREAM_MUSIC
        const val CYCLE_SAMPLES = 8192
        const val FREQ_FROM = 18000
        const val FREQ_TO = 22000

        fun chirp(sampleRate: Int): ShortArray {
            val samples = ShortArray(CYCLE_SAMPLES)
            for (i in 0 until CYCLE_SAMPLES) {
                val d = i.toDouble()
                val frequency = ((FREQ_TO - FREQ_FROM) * i).toDouble() / 8191.0 + FREQ_FROM.toDouble()
                val value = (Math.cos(d * 6.283185307179586 * frequency / sampleRate.toDouble()) *
                    Math.sin(3.141592653589793 * d / 8192.0)).toFloat()
                samples[i] = (32767.0f * value).toInt().toShort()
            }
            return samples
        }
    }

    @Synchronized
    fun play() {
        if (playing) return
        playing = true
        val current = executor
        val service = if (current == null || current.isShutdown) {
            Executors.newSingleThreadExecutor().also { executor = it }
        } else {
            current
        }
        service.submit {
            val failed = playLoop()
            if (failed && playing && restartsLeft.decrementAndGet() != 0) {
                playing = false
                handler.postDelayed({ play() }, 10_000L)
            }
        }
    }

    private fun sonarVolume(): Int {
        val max = audioManager.getStreamMaxVolume(STREAM)
        return minOf(max, maxOf(max / 4, max - 1))
    }

    private fun headsetConnected(): Boolean {
        val types = setOf(
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        )
        return audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in types }
    }

    private fun assureStreamVolume(target: Int) {
        runCatching {
            if (audioManager.isStreamMute(STREAM)) {
                audioManager.adjustStreamVolume(STREAM, AudioManager.ADJUST_UNMUTE, 0)
            }
        }
        val current = audioManager.getStreamVolume(STREAM)
        if (current == target || headsetConnected()) return
        handler.postDelayed({
            runCatching { audioManager.setStreamVolume(STREAM, target, 0) }
                .onFailure { Log.w(TAG, "Could not set sonar volume: ${it.message}") }
        }, 500L)
    }

    private fun playLoop(): Boolean {
        var track: AudioTrack? = null
        try {
            val current = audioManager.getStreamVolume(STREAM)
            val persisted = preferences.getInt(KEY_REVERT_VOLUME, -1)
            if (persisted != -1) {
                revertVolume = persisted
            } else {
                revertVolume = current
                preferences.edit().putInt(KEY_REVERT_VOLUME, current).apply()
            }
            Log.d(TAG, "Sonar volume $current -> ${sonarVolume()} of ${audioManager.getStreamMaxVolume(STREAM)}")
            assureStreamVolume(sonarVolume())

            val minBuffer = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            track = AudioTrack(
                STREAM,
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer, sampleRate * 10),
                AudioTrack.MODE_STREAM
            )
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                Log.e(TAG, "Audio track not initialized (state=${track.state})")
                return true
            }
            val samples = chirp(sampleRate)
            track.play()
            Log.d(TAG, "Ultrasound play loop started at $sampleRate Hz.")
            var writes = 0
            var errors = 0
            while (playing && !Thread.currentThread().isInterrupted) {
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    Thread.sleep(10L)
                    continue
                }
                val written = track.write(samples, 0, CYCLE_SAMPLES)
                if (written <= 0) {
                    Log.e(TAG, "AudioTrack write error: $written")
                    errors++
                    if (errors >= 10) return true
                    TimeUnit.MILLISECONDS.sleep(10L)
                    continue
                }
                if (writes > 50) {
                    onSoundStarted?.let {
                        onSoundStarted = null
                        it()
                    }
                }
                if (writes % 300 == 0) {
                    assureStreamVolume(sonarVolume())
                }
                writes++
            }
            return false
        } catch (e: InterruptedException) {
            return false
        } catch (e: Exception) {
            Log.e(TAG, "Error in playback thread: ${e.message}", e)
            return true
        } finally {
            runCatching {
                track?.stop()
                track?.release()
            }
        }
    }

    @Synchronized
    fun stop() {
        playing = false
        handler.removeCallbacksAndMessages(null)
        val service = executor
        executor = null
        if (service != null) {
            service.shutdownNow()
            runCatching { service.awaitTermination(10L, TimeUnit.SECONDS) }
        }
        val revert = revertVolume
        if (revert > -1) {
            runCatching { audioManager.setStreamVolume(STREAM, revert, 0) }
            preferences.edit().remove(KEY_REVERT_VOLUME).apply()
            revertVolume = -1
        }
        Log.d(TAG, "Ultrasound play loop stopped.")
    }
}
