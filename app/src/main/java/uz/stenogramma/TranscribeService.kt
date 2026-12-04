package uz.stenogramma

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import java.io.File
import kotlin.concurrent.thread

class TranscribeService : Service() {
    companion object {
        const val STOP = "uz.stenogramma.STOP_TRANSCRIBE"
        const val FILE = "file"
        const val LANGUAGE = "language"   // auto, uz, ru
        const val SPEAKERS = "speakers"   // -1 не различать, 0 авто, 2..8
        @Volatile var running = false
        @Volatile var status = ""
        private const val THREADS = 4
    }

    @Volatile private var cancelled = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            cancelled = true
            status = "Останавливается после текущего фрагмента…"
            if (!running) stopSelf()
            return START_NOT_STICKY
        }
        val path = intent?.getStringExtra(FILE)
        if (running || intent == null || path == null) return START_NOT_STICKY
        val language = intent.getStringExtra(LANGUAGE) ?: "auto"
        val speakers = intent.getIntExtra(SPEAKERS, 0)
        val stop = Intent(this, TranscribeService::class.java).setAction(STOP)
        startForeground(2, Notify.build(this, "Идёт расшифровка", stop), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        running = true
        cancelled = false
        status = "Загрузка модели…"
        thread { work(File(path), language, speakers) }
        return START_NOT_STICKY
    }

    // Android 15+ ограничивает длительность фоновой службы этого типа.
    override fun onTimeout(startId: Int, fgsType: Int) {
        cancelled = true
        stopSelf()
    }

    @SuppressLint("WakelockTimeout")
    private fun work(wav: File, language: String, speakers: Int) {
        val lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "stenogramma:transcribe")
        try {
            lock.acquire()
            val total = Wav.sampleCount(wav)
            val duration = total.toDouble() / RATE
            val out = Store.textFor(wav)
            val lines = ArrayList<Line>()
            val model = Whisper.nativeInit(Store.whisperModel(this).absolutePath)
            check(model != 0L) { "Не удалось загрузить модель распознавания" }
            try {
                var pos = 0
                while (pos < total && !cancelled) {
                    status = "Расшифровка: ${pos * 100L / total}%"
                    var window = Wav.read(wav, pos, minOf(28 * RATE, total - pos))
                    if (pos + window.size < total) window = window.copyOf(Audio.cutPoint(window, 18 * RATE))
                    val offset = pos.toDouble() / RATE
                    val length = window.size.toDouble() / RATE
                    pos += window.size
                    // тишину пропускаем: на ней модель может придумывать текст
                    if (Audio.rms(window) < 0.0015f) continue
                    val input = if (window.size < RATE * 11 / 10) window.copyOf(RATE * 11 / 10) else window
                    val lang = if (language != "auto") language
                        else if (Whisper.nativeIsRussian(model, input, THREADS)) "ru" else "uz"
                    val bytes = Whisper.nativeTranscribe(model, input, lang, THREADS)
                        ?: error("Ошибка распознавания на ${Transcript.clock(offset)}")
                    for (row in String(bytes, Charsets.UTF_8).lineSequence()) {
                        val p = row.split('\t')
                        if (p.size < 3 || p[2].isBlank()) continue
                        val a = minOf(p[0].toLong() / 100.0, length)
                        val b = minOf(p[1].toLong() / 100.0, length)
                        lines.add(Line(offset + a, offset + b, lang, p[2]))
                    }
                    out.writeText(Transcript.render(wav.nameWithoutExtension, duration, lines, "ВНИМАНИЕ: расшифровка не завершена."))
                }
            } finally {
                Whisper.nativeFree(model)
            }
            if (cancelled) {
                status = "Остановлено, сохранена часть текста"
                return
            }
            // Сначала сохраняем текст, потом пробуем различить говорящих.
            out.writeText(Transcript.render(wav.nameWithoutExtension, duration, lines, ""))
            val seg = Store.segmentationModel(this)
            val emb = Store.embeddingModel(this)
            status = "Готово"
            if (speakers >= 0 && seg.exists() && emb.exists() && total > RATE) {
                status = "Текст сохранён. Определяются говорящие…"
                try {
                    val turns = Diarizer.run(seg, emb, Wav.read(wav, 0, total), speakers)
                    val marked = Transcript.assignSpeakers(lines, turns)
                    out.writeText(Transcript.render(wav.nameWithoutExtension, duration, marked, ""))
                    status = "Готово"
                } catch (e: Throwable) {
                    status = "Текст готов, говорящих определить не удалось: ${e.message ?: e.javaClass.simpleName}"
                }
            }
        } catch (e: Throwable) {
            status = "Ошибка: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            if (lock.isHeld) lock.release()
            running = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }
}
