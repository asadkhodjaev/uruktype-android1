package uz.stenogramma

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import java.io.File
import kotlin.concurrent.thread

class TranscribeService : Service() {
    companion object {
        const val STOP = "uz.stenogramma.STOP_TRANSCRIBE"
        const val FILE = "file"
        const val LANGUAGE = "language"
        const val SPEAKERS = "speakers"
        @Volatile var running = false
        @Volatile var status = ""
        @Volatile var progressPercent = 0
        @Volatile private var segmentActive = false
        @Volatile private var startedAt = 0L
        private const val THREADS = 4

        fun displayStatus(): String {
            if (!running) return status
            val elapsed = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L) / 1000.0
            val part = if (segmentActive) runCatching {
                " · фрагмент: ${Whisper.nativeProgress()}%"
            }.getOrDefault("") else ""
            return "$status$part\nПрошло: ${Transcript.clock(elapsed)}"
        }
    }

    @Volatile private var cancelled = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            cancelled = true
            runCatching { Whisper.nativeCancel() }
            status = "Останавливается…"
            if (!running) stopSelf()
            return START_NOT_STICKY
        }
        val path = intent?.getStringExtra(FILE)
        if (running || intent == null || path == null) return START_NOT_STICKY
        val language = intent.getStringExtra(LANGUAGE) ?: "ru"
        val speakers = intent.getIntExtra(SPEAKERS, -1)
        val stop = Intent(this, TranscribeService::class.java).setAction(STOP)
        startForeground(2, Notify.build(this, "Идёт расшифровка", stop), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        running = true
        cancelled = false
        segmentActive = false
        startedAt = SystemClock.elapsedRealtime()
        progressPercent = 0
        status = "Подготовка модели…"
        thread { work(File(path), language, speakers) }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        cancelled = true
        runCatching { Whisper.nativeCancel() }
        stopSelf()
    }

    @SuppressLint("WakelockTimeout")
    private fun work(wav: File, language: String, speakers: Int) {
        val lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "stenogramma:transcribe")
        try {
            lock.acquire()
            val total = Wav.sampleCount(wav)
            check(total >= RATE / 2) { "Запись слишком короткая или пустая" }
            val duration = total.toDouble() / RATE
            val out = Store.textFor(wav)
            val lines = ArrayList<Line>()
            Store.missingModel(this, language)?.let { error(it) }
            var chosenLanguage = if (language == "auto") "ru" else language
            fun loadModel(lang: String): Long {
                val file = Store.whisperModel(this, lang)
                check(Store.isWhisperModel(file)) { "Модель ${lang.uppercase()} не загружена или повреждена" }
                status = "Загрузка модели ${lang.uppercase()} (${file.length() / (1024L * 1024L)} МиБ)…"
                return Whisper.nativeInit(file.absolutePath).also { handle ->
                    check(handle != 0L) { "Модель ${lang.uppercase()} не загрузилась. Проверьте формат и свободную память." }
                }
            }
            if (cancelled) { status = "Остановлено"; return }
            var model = loadModel(chosenLanguage)
            var audibleWindows = 0
            try {
                check(Whisper.nativeIsMultilingual(model)) { "Эта модель только для английского языка. Выберите другую." }
                if (language == "auto" && !cancelled) {
                    status = "Определение языка по первому фрагменту речи…"
                    var probePos = 0
                    var probe: FloatArray? = null
                    while (probePos < total && !cancelled) {
                        val w = Wav.read(wav, probePos, minOf(20 * RATE, total - probePos))
                        if (Audio.rms(w) >= 0.0015f) { probe = w; break }
                        probePos += w.size
                    }
                    if (cancelled) { status = "Остановлено"; return }
                    checkNotNull(probe) { "На записи не обнаружен звук. Проверьте микрофон." }
                    chosenLanguage = Whisper.nativeDetectRuUz(model, probe, THREADS)
                        ?: error("Не удалось определить язык. Выберите русский или узбекский вручную.")
                    if (cancelled) { status = "Остановлено"; return }
                    if (chosenLanguage == "uz") {
                        Whisper.nativeFree(model)
                        model = 0L
                        model = loadModel(chosenLanguage)
                        check(Whisper.nativeIsMultilingual(model)) { "Модель UZ только для английского языка." }
                    }
                }
                val maxSeconds = if (chosenLanguage == "uz") 24 else 28
                val minSeconds = if (chosenLanguage == "uz") 15 else 18
                var pos = 0
                while (pos < total && !cancelled) {
                    var window = Wav.read(wav, pos, minOf(maxSeconds * RATE, total - pos))
                    if (pos + window.size < total) window = window.copyOf(Audio.cutPoint(window, minSeconds * RATE))
                    val offset = pos.toDouble() / RATE
                    val length = window.size.toDouble() / RATE
                    pos += window.size
                    if (Audio.rms(window) < 0.0015f) {
                        progressPercent = (pos * 100L / total).toInt()
                        status = "Пропущена тишина: ${pos * 100L / total}%"
                        continue
                    }
                    audibleWindows++
                    val input = if (window.size < RATE * 11 / 10) window.copyOf(RATE * 11 / 10) else window
                    if (cancelled) break
                    status = "Расшифровка ${chosenLanguage.uppercase()} · ${Transcript.clock(offset)} — ${Transcript.clock(offset + length)}\nОбработка записи: ${((offset / duration) * 100).toInt()}%"
                    segmentActive = true
                    val bytes = try {
                        Whisper.nativeTranscribe(model, input, chosenLanguage, THREADS)
                    } finally {
                        segmentActive = false
                    }
                    if (cancelled) break
                    checkNotNull(bytes) { "Whisper: ошибка распознавания на ${Transcript.clock(offset)}" }
                    for (row in String(bytes, Charsets.UTF_8).lineSequence()) {
                        val p = row.split('\t', limit = 4)
                        if (p.size < 4 || p[3].isBlank()) continue
                        val a = minOf(p[0].toLong() / 100.0, length)
                        val b = minOf(p[1].toLong() / 100.0, length)
                        lines.add(Line(offset + a, offset + b, p[2], p[3]))
                    }
                    progressPercent = (pos * 100L / total).toInt()
                    if (lines.isNotEmpty()) {
                        out.writeText(Transcript.render(wav.nameWithoutExtension, duration, lines, "ВНИМАНИЕ: расшифровка не завершена."))
                    }
                }
            } finally {
                segmentActive = false
                if (model != 0L) Whisper.nativeFree(model)
            }
            if (cancelled) {
                status = if (lines.isEmpty()) "Остановлено, текст ещё не получен" else "Остановлено, сохранена часть текста"
                return
            }
            if (lines.isEmpty()) {
                status = if (audibleWindows == 0) "На записи не обнаружен звук. Проверьте микрофон." else
                    "Звук обнаружен, но текст не распознан. Попробуйте выбрать язык вручную и сделать короткую запись."
                return
            }
            out.writeText(Transcript.render(wav.nameWithoutExtension, duration, lines, ""))
            val seg = Store.segmentationModel(this)
            val emb = Store.embeddingModel(this)
            status = "Готово: ${lines.size} фрагментов. Нажмите «Показать текст»."
            if (speakers >= 0 && seg.exists() && emb.exists() && total > RATE && !cancelled) {
                status = "Текст сохранён. Определяются говорящие…"
                try {
                    val turns = Diarizer.run(seg, emb, Wav.read(wav, 0, total), speakers)
                    val marked = Transcript.assignSpeakers(lines, turns)
                    out.writeText(Transcript.render(wav.nameWithoutExtension, duration, marked, ""))
                    status = "Готово: ${lines.size} фрагментов. Нажмите «Показать текст»."
                } catch (e: Throwable) {
                    status = "Текст готов, говорящих определить не удалось: ${e.message ?: e.javaClass.simpleName}"
                }
            }
        } catch (e: Throwable) {
            status = "Ошибка: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            segmentActive = false
            if (lock.isHeld) lock.release()
            running = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }
}
