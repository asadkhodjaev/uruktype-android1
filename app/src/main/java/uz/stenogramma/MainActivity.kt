package uz.stenogramma

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Spinner
import android.widget.RadioGroup
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var files: List<File> = emptyList()
    @Volatile private var importing = false

    private var previewKey = ""
    private val speakerChoices = listOf(-1 to "Не различать говорящих", 0 to "Автоматически") +
        (2..8).map { it to "Говорящих: $it" }

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    private fun <T : View> view(id: Int): T = findViewById(id)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // служебный текст не попадает в снимки экрана и список недавних приложений
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.activity_main)
        view<View>(R.id.root).setOnApplyWindowInsetsListener { v, insets ->
            val b = insets.getInsets(WindowInsets.Type.systemBars())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        fill(R.id.recordings, listOf("Нет записей"))
        fill(R.id.speakers, speakerChoices.map { it.second })
        view<RadioGroup>(R.id.language).check(R.id.languageRu)

        view<Button>(R.id.record).setOnClickListener { toggleRecord() }
        view<Button>(R.id.transcribe).setOnClickListener { toggleTranscribe() }
        view<Button>(R.id.show).setOnClickListener { withText { showText(it) } }
        view<Button>(R.id.share).setOnClickListener { withText { share(it) } }
        view<Button>(R.id.save).setOnClickListener { withText { saveAs(it) } }
        view<Button>(R.id.delete).setOnClickListener { delete() }
        view<Button>(R.id.modelSettings).setOnClickListener {
            setModelPanel(view<View>(R.id.modelPanel).visibility != View.VISIBLE)
        }
        view<TextView>(R.id.transcriptPreview).setOnClickListener { withText { showText(it) } }
        view<Button>(R.id.modelWhisperRu).setOnClickListener { pick(10) }
        view<Button>(R.id.modelWhisperUz).setOnClickListener { pick(13) }
        view<Button>(R.id.modelDownloadUz).setOnClickListener {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Store.UZ_DOWNLOAD)))
            }.onFailure { toast("Не удалось открыть браузер") }
        }
        view<Button>(R.id.modelSegmentation).setOnClickListener { pick(11) }
        view<Button>(R.id.modelEmbedding).setOnClickListener { pick(12) }
    }

    private fun setModelPanel(expanded: Boolean) {
        view<View>(R.id.modelPanel).visibility = if (expanded) View.VISIBLE else View.GONE
        view<Button>(R.id.modelSettings).text =
            if (expanded) "Настройки моделей  ▴" else "Настройки моделей  ▾"
    }

    override fun onResume() { super.onResume(); handler.post(tick) }
    override fun onPause() { handler.removeCallbacks(tick); super.onPause() }

    private fun fill(id: Int, items: List<String>) {
        view<Spinner>(id).adapter = ArrayAdapter(this, R.layout.spinner_current, items).apply {
            setDropDownViewResource(R.layout.spinner_option)
        }
    }

    private fun selected(): File? = files.getOrNull(view<Spinner>(R.id.recordings).selectedItemPosition)

    private fun refresh() {
        val recording = RecordService.recording
        val busy = TranscribeService.running
        val list = Store.records(this).listFiles { f -> f.extension == "wav" }
            ?.filterNot { recording && it.lastModified() > System.currentTimeMillis() - 3000 }
            ?.sortedByDescending { it.name } ?: emptyList()
        if (list != files) {
            val keep = selected()
            files = list
            fill(R.id.recordings, if (list.isEmpty()) listOf("Нет записей") else list.map { it.nameWithoutExtension })
            view<Spinner>(R.id.recordings).setSelection(maxOf(0, list.indexOf(keep)))
        }
        val current = selected()
        val time = if (recording) RecordService.seconds.toDouble()
            else current?.let { Wav.sampleCount(it).toDouble() / RATE } ?: 0.0
        view<TextView>(R.id.recordTimer).text = Transcript.clock(time)
        view<TextView>(R.id.recordHint).text =
            if (recording) "Идёт запись · до 60 минут"
            else if (current != null) "Длительность выбранной записи"
            else "До 60 минут · запись на устройстве"
        view<Button>(R.id.record).text = if (recording) "■  Остановить запись" else "●  Начать запись"
        view<Button>(R.id.record).isEnabled = recording || (!busy && !importing)
        view<Button>(R.id.transcribe).text = if (busy) "Остановить распознавание" else "Распознать запись"
        view<Button>(R.id.transcribe).isEnabled = busy || (!recording && !importing && current != null)
        view<Button>(R.id.delete).isEnabled = !busy && !recording && !importing && current != null

        val controlsEnabled = !busy && !recording && !importing
        view<Spinner>(R.id.recordings).isEnabled = controlsEnabled
        view<Spinner>(R.id.speakers).isEnabled = controlsEnabled
        for (id in intArrayOf(R.id.languageRu, R.id.languageUz, R.id.languageAuto, R.id.modelWhisperRu,
            R.id.modelWhisperUz, R.id.modelDownloadUz, R.id.modelSegmentation, R.id.modelEmbedding)) {
            view<View>(id).isEnabled = controlsEnabled
        }
        view<TextView>(R.id.status).text = when {
            importing -> "Копируется файл модели…"
            RecordService.error.isNotEmpty() -> "Ошибка записи: ${RecordService.error}"
            recording -> "Запись сохраняется локально."
            else -> TranscribeService.displayStatus().ifBlank { "Готово к работе" }
        }
        val progress = view<ProgressBar>(R.id.progress)
        progress.visibility = if (busy || importing) View.VISIBLE else View.GONE
        val percent = TranscribeService.progressPercent
        progress.isIndeterminate = importing || (busy && percent == 0)
        if (!progress.isIndeterminate) progress.progress = percent

        fun mark(f: File) = if (f.exists()) "✓" else "○"
        fun modelStatus(language: String, label: String): String {
            val f = Store.whisperModel(this, language)
            return if (Store.isWhisperModel(f)) "✓ $label · ${f.length() / (1024L * 1024L)} МиБ"
                else "○ $label · не загружена"
        }
        view<TextView>(R.id.models).text =
            modelStatus("ru", "Русский") + "\n" + modelStatus("uz", "Узбекский") + "\n" +
            "${mark(Store.segmentationModel(this))} Сегментация    ${mark(Store.embeddingModel(this))} Голоса"


        refreshPreview(current)
    }

    private fun refreshPreview(wav: File?) {
        val file = wav?.let { Store.textFor(it) }?.takeIf { it.exists() && it.length() > 0 }
        val hasText = file != null
        view<Button>(R.id.show).isEnabled = hasText
        view<Button>(R.id.share).isEnabled = hasText
        view<Button>(R.id.save).isEnabled = hasText
        val key = if (file == null) "empty" else "${file.absolutePath}:${file.lastModified()}:${file.length()}"
        if (key == previewKey) return
        previewKey = key
        val preview = view<TextView>(R.id.transcriptPreview)
        if (file == null) {
            preview.text = "Здесь появится распознанный текст"
            preview.setTextColor(0xff607080.toInt())
        } else {
            val raw = runCatching {
                file.bufferedReader().use { reader ->
                    val buffer = CharArray(4096)
                    val count = reader.read(buffer)
                    if (count > 0) String(buffer, 0, count) else ""
                }
            }.getOrDefault("")
            preview.text = raw.substringAfter("\n\n", raw).ifBlank { raw }
            preview.setTextColor(getColor(R.color.navy))
        }
    }

    private fun toggleRecord() {
        if (RecordService.recording) {
            startService(Intent(this, RecordService::class.java).setAction(RecordService.STOP))
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, "android.permission.POST_NOTIFICATIONS"), 1)
            return
        }
        startForegroundService(Intent(this, RecordService::class.java))
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            !RecordService.recording && !TranscribeService.running) {
            startForegroundService(Intent(this, RecordService::class.java))
        }
    }

    private fun toggleTranscribe() {
        val intent = Intent(this, TranscribeService::class.java)
        if (TranscribeService.running) {
            startService(intent.setAction(TranscribeService.STOP))
            return
        }
        val file = selected() ?: return
        if (importing) return toast("Дождитесь копирования модели")
        val language = when (view<RadioGroup>(R.id.language).checkedRadioButtonId) {
            R.id.languageRu -> "ru"
            R.id.languageUz -> "uz"
            else -> "auto"
        }
        Store.missingModel(this, language)?.let {
            setModelPanel(true)
            toast(it)
            return
        }
        intent.putExtra(TranscribeService.FILE, file.absolutePath)
        intent.putExtra(TranscribeService.LANGUAGE, language)
        intent.putExtra(TranscribeService.SPEAKERS, speakerChoices[view<Spinner>(R.id.speakers).selectedItemPosition].first)
        startForegroundService(intent)
    }

    private fun withText(action: (File) -> Unit) {
        val text = selected()?.let { Store.textFor(it) }
        if (text == null || !text.exists()) toast("Расшифровки ещё нет") else action(text)
    }

    private fun showText(file: File) {
        AlertDialog.Builder(this).setTitle(file.name).setMessage(file.readText())
            .setPositiveButton("Закрыть", null).show()
    }

    private fun share(file: File) {
        AlertDialog.Builder(this)
            .setTitle("Передать текст?")
            .setMessage("Файл уйдёт в выбранное приложение. Если это облачный сервис (ChatGPT, Claude и другие), служебный текст покинет телефон.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Передать") { _, _ ->
                val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(send, "Передать расшифровку"))
            }.show()
    }

    private var pendingSave: File? = null

    private fun saveAs(file: File) {
        pendingSave = file
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/plain").putExtra(Intent.EXTRA_TITLE, file.name)
        startActivityForResult(intent, 20)
    }

    private fun delete() {
        val file = selected() ?: return
        AlertDialog.Builder(this)
            .setMessage("Удалить запись ${file.nameWithoutExtension} и её расшифровку без восстановления?")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Удалить") { _, _ -> Store.textFor(file).delete(); file.delete(); refresh() }
            .show()
    }

    private fun pick(code: Int) {
        if (TranscribeService.running || importing) return toast("Дождитесь окончания текущей операции")
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        startActivityForResult(intent, code)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            10 -> importModel(uri, Store.whisperModel(this, "ru"), true)
            13 -> importModel(uri, Store.whisperModel(this, "uz"), true)
            11 -> importModel(uri, Store.segmentationModel(this))
            12 -> importModel(uri, Store.embeddingModel(this))
            20 -> pendingSave?.let { src ->
                contentResolver.openOutputStream(uri, "wt")?.use { out -> src.inputStream().use { it.copyTo(out) } }
                toast("Сохранено")
            }
        }
    }

    private fun importModel(uri: Uri, target: File, speechModel: Boolean = false) {
        importing = true
        thread {
            val tmp = File(target.path + ".part")
            val result = runCatching {
                contentResolver.openInputStream(uri)!!.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                check(tmp.length() > 0) { "Файл пуст" }
                if (speechModel) Store.validateImport(tmp)
                check(tmp.renameTo(target)) { "Не удалось сохранить файл" }
            }
            tmp.delete()
            importing = false
            runOnUiThread {
                toast(result.exceptionOrNull()?.message ?: "Модель загружена")
                refresh()
            }
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
}
