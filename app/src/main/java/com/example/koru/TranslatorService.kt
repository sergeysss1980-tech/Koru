package com.example.koru

import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.*
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.*
import android.widget.*
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue

class TranslatorService : Service() {

    companion object { @Volatile var alive = false }

    private lateinit var wm: WindowManager
    private lateinit var audio: AudioManager
    private lateinit var lp: WindowManager.LayoutParams
    private var panel: LinearLayout? = null
    private var bubble: TextView? = null
    private var current: View? = null
    private var tts: TextToSpeech? = null
    private var record: AudioRecord? = null
    @Volatile private var running = false
    private var origVolume = 3
    private var transVolume = 7

    private val main = Handler(Looper.getMainLooper())
    private val queue = LinkedBlockingQueue<ByteArray>()
    private var recognizer: SpeechRecognizer? = null
    private var translator: Translator? = null
    private var busy = false

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent, f: Int, id: Int): Int {
        val ch = NotificationChannel("koru", "Переводчик", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        val n = Notification.Builder(this, "koru")
            .setContentTitle("Переводчик работает")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        if (alive) return START_NOT_STICKY
        alive = true

        audio = getSystemService(AUDIO_SERVICE) as AudioManager
        wm = getSystemService(WINDOW_SERVICE) as WindowManager

        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(i.getIntExtra("code", 0), i.getParcelableExtra("data")!!)
        setupRecorder(mp)

        tts = TextToSpeech(this) { status ->
            val r = tts?.setLanguage(Locale("ru"))
            if (status != TextToSpeech.SUCCESS) say("Озвучка не запустилась")
            else if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED)
                say("В телефоне нет русского голоса для озвучки")
        }
        setupSpeech()
        showPanel()
        return START_NOT_STICKY
    }

    private fun say(t: String) {
        main.post { Toast.makeText(this, t, Toast.LENGTH_LONG).show() }
    }

    private fun setupRecorder(mp: MediaProjection) {
        val cfg = AudioPlaybackCaptureConfiguration.Builder(mp)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA).build()
        val fmt = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(16000)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        record = AudioRecord.Builder().setAudioFormat(fmt)
            .setAudioPlaybackCaptureConfig(cfg).build()
    }

    // ---------- Распознавание и перевод ----------

    private fun koIntent(): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }

    private fun setupSpeech() {
        val t = Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.KOREAN)
                .setTargetLanguage(TranslateLanguage.RUSSIAN).build())
        translator = t
        t.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener { say("Пакет перевода готов") }
            .addOnFailureListener { say("Не скачался пакет перевода, проверь интернет") }

        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
            say("На телефоне нет встроенного распознавания речи")
            return
        }
        val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
        recognizer = r
        r.setRecognitionListener(listener)
        r.checkRecognitionSupport(koIntent(), mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(s: RecognitionSupport) {
                if (!s.installedOnDeviceLanguages.any { it.startsWith("ko") }) {
                    say("Скачиваю корейский пакет распознавания")
                    r.triggerModelDownload(koIntent())
                } else {
                    say("Корейский пакет распознавания есть")
                }
            }
            override fun onError(error: Int) { say("Проверка пакета, ошибка $error") }
        })
    }

    private val listener = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
            val text = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
            if (!text.isNullOrBlank()) {
                say("4. Распознано: $text")
                translateAndSpeak(text)
            } else {
                say("4. Распознавание вернуло пустоту")
                finishOne()
            }
        }
        override fun onError(error: Int) {
            say("4. Ошибка распознавания: код $error")
            finishOne()
        }
        override fun onReadyForSpeech(p: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(v: Float) {}
        override fun onBufferReceived(b: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(p: Bundle?) {}
        override fun onEvent(t: Int, p: Bundle?) {}
    }

    private fun translateAndSpeak(ko: String) {
        val t = translator
        if (t == null) { finishOne(); return }
        t.translate(ko)
            .addOnSuccessListener { ru ->
                say("5. Перевод: $ru")
                speak(ru)
                finishOne()
            }
            .addOnFailureListener { say("5. Ошибка перевода"); finishOne() }
    }

    private fun finishOne() {
        busy = false
        processNext()
    }

    // Только в главном потоке
    private fun processNext() {
        if (busy || !running) return
        val r = recognizer
        if (r == null) { say("Распознаватель не создан"); return }
        val pcm = queue.poll() ?: return
        busy = true
        say("3. Отправляю кусок на распознавание")

        val pipe = ParcelFileDescriptor.createPipe()
        val readSide = pipe[0]
        val writeSide = pipe[1]
        Thread {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(writeSide).use { it.write(pcm) }
            } catch (_: Exception) {}
        }.start()

        val i = koIntent().apply {
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readSide)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000)
        }
        r.startListening(i)
    }

    // ---------- Запуск и остановка ----------

    private fun startTranslation() {
        running = true
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, origVolume, 0)
        say("Старт. Громкость оригинала: $origVolume")
        record?.startRecording()
        say("Состояние записи: ${record?.recordingState} (3 значит идёт)")
        Thread {
            val chunk = ByteArray(16000 * 2 * 5) // 5 секунд
            while (running) {
                val n = record!!.read(chunk, 0, chunk.size)
                if (n <= 0) {
                    say("Ошибка чтения звука: $n")
                    break
                }
                var peak = 0
                var k = 0
                while (k + 1 < n) {
                    val s = ((chunk[k + 1].toInt() shl 8) or (chunk[k].toInt() and 0xFF))
                        .toShort().toInt()
                    if (Math.abs(s) > peak) peak = Math.abs(s)
                    k += 2
                }
                say("2. Звук из ролика, уровень: $peak (0 значит тишина)")
                queue.offer(chunk.copyOf(n))
                while (queue.size > 3) queue.poll()
                main.post { processNext() }
            }
        }.start()
    }

    private fun stopTranslation() {
        running = false
        try { record?.stop() } catch (_: Exception) {}
        queue.clear()
        try { recognizer?.cancel() } catch (_: Exception) {}
        busy = false
        tts?.stop()
    }

    private fun speak(text: String) {
        tts?.setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY).build())
        audio.setStreamVolume(AudioManager.STREAM_ACCESSIBILITY, transVolume, 0)
        tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "koru")
    }

    // ---------- Панель ----------

    private fun swapTo(v: View) {
        current?.let { wm.removeView(it) }
        wm.addView(v, lp)
        current = v
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDrag(v: View, onTap: (() -> Unit)? = null, onDouble: (() -> Unit)? = null) {
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean { onTap?.invoke(); return true }
            override fun onDoubleTap(e: MotionEvent): Boolean { onDouble?.invoke(); return true }
        })
        var sx = 0; var sy = 0; var tx = 0f; var ty = 0f
        v.setOnTouchListener { _, e ->
            gd.onTouchEvent(e)
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = lp.x; sy = lp.y; tx = e.rawX; ty = e.rawY }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = sx + (e.rawX - tx).toInt()
                    lp.y = sy + (e.rawY - ty).toInt()
                    current?.let { wm.updateViewLayout(it, lp) }
                }
            }
            true
        }
    }

    private fun showPanel() {
        val maxO = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val maxT = audio.getStreamMaxVolume(AudioManager.STREAM_ACCESSIBILITY)
        origVolume = origVolume.coerceAtMost(maxO)
        transVolume = transVolume.coerceAtMost(maxT)

        lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT)
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = 40
        lp.y = 300

        val b = TextView(this).apply {
            text = "RU"
            setTextColor(Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
            minWidth = 150
            minHeight = 150
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xCC1565C0.toInt())
            }
        }
        bubble = b

        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0x88000000.toInt())
            setPadding(24, 24, 24, 24)
            minimumWidth = 650
        }
        val title = TextView(this).apply {
            text = "☰ Переводчик"
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(8, 16, 24, 16)
        }
        val close = Button(this).apply {
            text = "✕"
            setOnClickListener { stopSelf() }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(close)
        }
        val btn = Button(this).apply {
            text = "Начать перевод"
            setOnClickListener {
                if (running) { stopTranslation(); text = "Начать перевод" }
                else { startTranslation(); text = "Остановить перевод" }
            }
        }
        fun label(t: String) = TextView(this).apply { text = t; setTextColor(Color.WHITE) }
        fun slider(max: Int, init: Int, onChange: (Int) -> Unit) = SeekBar(this).apply {
            this.max = max; progress = init
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, v: Int, u: Boolean) = onChange(v)
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        p.addView(header)
        p.addView(btn)
        p.addView(label("Громкость оригинала"))
        p.addView(slider(maxO, origVolume) {
            origVolume = it
            if (running) audio.setStreamVolume(AudioManager.STREAM_MUSIC, it, 0)
        })
        p.addView(label("Громкость перевода"))
        p.addView(slider(maxT, transVolume) { transVolume = it })
        panel = p

        attachDrag(title, onDouble = { swapTo(b) })
        attachDrag(b, onTap = { swapTo(p) })

        swapTo(p)
    }

    override fun onDestroy() {
        stopTranslation()
        current?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        try { recognizer?.destroy() } catch (_: Exception) {}
        translator?.close()
        record?.release()
        tts?.shutdown()
        alive = false
        super.onDestroy()
    }
}
