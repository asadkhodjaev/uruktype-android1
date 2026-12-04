package uz.stenogramma

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import android.os.PowerManager
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class RecordService : Service() {
    companion object {
        const val STOP = "uz.stenogramma.STOP_RECORD"
        @Volatile var recording = false
        @Volatile var seconds = 0
        @Volatile var error = ""
    }

    @Volatile private var stopRequested = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopRequested = true
            if (!recording) stopSelf()
            return START_NOT_STICKY
        }
        if (recording) return START_NOT_STICKY
        val stop = Intent(this, RecordService::class.java).setAction(STOP)
        startForeground(1, Notify.build(this, "Идёт запись", stop), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        recording = true
        stopRequested = false
        seconds = 0
        error = ""
        val name = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
        val file = File(Store.records(this), "$name.wav")
        thread { record(file) }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission", "WakelockTimeout")
    private fun record(file: File) {
        val lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "stenogramma:record")
        var mic: AudioRecord? = null
        try {
            lock.acquire()
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE * 4)
            )
            mic = recorder
            check(recorder.state == AudioRecord.STATE_INITIALIZED) { "Микрофон недоступен" }
            val buf = ByteArray(RATE / 5 * 2)
            val limit = MAX_SECONDS * RATE * 2
            var written = 0
            var patched = 0
            RandomAccessFile(file, "rw").use { out ->
                out.write(Wav.header(0))
                recorder.startRecording()
                while (!stopRequested && written < limit) {
                    val n = recorder.read(buf, 0, minOf(buf.size, limit - written))
                    check(n >= 0) { "Ошибка чтения микрофона: $n" }
                    out.write(buf, 0, n)
                    written += n
                    seconds = written / (RATE * 2)
                    // раз в 10 секунд обновляем заголовок, чтобы запись не пропала при сбое
                    if (written - patched >= RATE * 20) {
                        out.seek(0); out.write(Wav.header(written)); out.seek(out.length())
                        patched = written
                    }
                }
                out.seek(0)
                out.write(Wav.header(written))
            }
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        } finally {
            mic?.release()
            if (lock.isHeld) lock.release()
            recording = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        stopRequested = true
        super.onDestroy()
    }
}
