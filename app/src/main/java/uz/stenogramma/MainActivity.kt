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
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var files: List<File> = emptyList()
    @Volatile private var importing = false

    private val languages = listOf("auto" to "Язык: автоопределение", "uz" to "Только узбекский", "ru" to "Только русский")
    private val speakerChoices = listOf(-1 to "Не различать говорящих", 0 to "Говорящие: авто") +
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
        fill(R.id.language, languages.map { it.second })
        fill(R.id.speakers, speakerChoices.map { it.second })

        view<Button>(R.id.record).setOnClickListener { toggleRecord() }
        view<Button>(R.id.transcribe).setOnClickListener { toggleTranscribe() }
        view<Button>(R.id.show).setOnClickListener { withText { showText(it) } }
        view<Button>(R.id.share).setOnClickListener { withText { share(it) } }
        view<Button>(R.id.save).setOnClickListener { withText { saveAs(it) } }
        view<Button>(R.id.delete).setOnClickListener { delete() }
        view<Button>(R.id.modelWhisper).setOnClickListener { pick(10) }
        view<Button>(R.id.modelDefault).setOnClickListener {
            if (TranscribeService.running || importing) {
                toast("Дождитесь окончания операции")
            } else {
                Store.selectExternal(this, false)
                toast("Выбрана встроенная модель")
                refresh()
            }
        }
        view<Button>(R.id.modelSegmentation).setOnClickListener { pick(11) }
        view<Button>(R.id.modelEmbedding).setOnClickListener { pick(12) }
    }

    override fun onResume() { super.onResume(); handler.post(tick) }
    override fun onPause() { handler.removeCallbacks(tick); super.onPause() }

    private fun fill(id: Int, items: List<String>) {
        view<Spinner>(id).adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items)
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
            fill(R.id.recordings, list.map { it.nameWithoutExtension })
            view<Spinner>(R.id.recordings).setSelection(maxOf(0, list.indexOf(keep)))
        }
        view<Button>(R.id.record).text =
            if (recording) "Остановить запись  ${Transcript.clock(RecordService.seconds.toDouble())}" else "Начать запись"
        view<Button>(R.id.record).isEnabled = recording || !busy
        view<Button>(R.id.transcribe).text = if (busy) "Остановить расшифровку" else "Расшифровать"
        view<Button>(R.id.transcribe).isEnabled = busy || (!recording && !importing && selected() != null)
        view<Button>(R.id.delete).isEnabled = !busy && !recording
        view<TextView>(R.id.status).text = when {
            importing -> "Копируется файл модели…"
            RecordService.error.isNotEmpty() -> "Ошибка записи: ${RecordService.error}"
            else -> TranscribeService.displayStatus()
        }
        fun mark(f: File) = if (f.exists()) "загружена" else "нет"
        view<TextView>(R.id.models).text =
            (if (Store.externalSelected(this))
                "Распознавание: своя модель (${Store.whisperModel(this).length() / (1024L * 1024L)} МБ)"
            else "Распознавание: встроенная модель (русский и узбекский)") + "\n" +
            "Сегментация: ${mark(Store.segmentationModel(this))}\n" +
            "Голоса: ${mark(Store.embeddingModel(this))}"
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
        intent.putExtra(TranscribeService.FILE, file.absolutePath)
        intent.putExtra(TranscribeService.LANGUAGE, languages[view<Spinner>(R.id.language).selectedItemPosition].first)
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
            10 -> importModel(uri, Store.whisperModel(this))
            11 -> importModel(uri, Store.segmentationModel(this))
            12 -> importModel(uri, Store.embeddingModel(this))
            20 -> pendingSave?.let { src ->
                contentResolver.openOutputStream(uri, "wt")?.use { out -> src.inputStream().use { it.copyTo(out) } }
                toast("Сохранено")
            }
        }
    }

    private fun importModel(uri: Uri, target: File) {
        importing = true
        thread {
            val tmp = File(target.path + ".part")
            val result = runCatching {
                contentResolver.openInputStream(uri)!!.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                check(tmp.length() > 0) { "Файл пуст" }
                if (target == Store.whisperModel(this)) {
                    check(Store.isWhisperModel(tmp)) {
                        "Это не модель Whisper GGML. Используйте ggml-*.bin либо встроенную модель."
                    }
                }
                check(tmp.renameTo(target)) { "Не удалось сохранить файл" }
                if (target == Store.whisperModel(this)) Store.selectExternal(this, true)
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
