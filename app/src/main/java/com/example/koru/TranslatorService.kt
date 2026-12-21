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
import android.os.IBinder
import android.speech.tts.TextToSpeech
import android.view.*
import android.widget.*
import java.util.Locale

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

        tts = TextToSpeech(this) { tts?.language = Locale("ru") }
        showPanel()
        return START_NOT_STICKY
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

    private fun startTranslation() {
        running = true
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, origVolume, 0)
        record?.startRecording()
        Thread {
            val chunk = ByteArray(16000 * 2 * 4)
            while (running) {
                val n = record!!.read(chunk, 0, chunk.size)
                if (n > 0) {
                    val ru = translateKoToRu(chunk.copyOf(n))
                    if (ru.isNotBlank()) speak(ru)
                }
            }
        }.start()
    }

    private fun stopTranslation() {
        running = false
        try { record?.stop() } catch (_: Exception) {}
        tts?.stop()
    }

    private fun speak(text: String) {
        tts?.setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY).build())
        audio.setStreamVolume(AudioManager.STREAM_ACCESSIBILITY, transVolume, 0)
        tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "koru")
    }

    // Сюда позже подключим распознавание корейского и перевод
    private fun translateKoToRu(pcm: ByteArray): String {
        return ""
    }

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

        // Маленький значок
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

        // Полная панель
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

        // Тащить за заголовок, двойной тап сворачивает
        attachDrag(title, onDouble = { swapTo(b) })
        // Тащить значок, тап разворачивает
        attachDrag(b, onTap = { swapTo(p) })

        swapTo(p)
    }

    override fun onDestroy() {
        stopTranslation()
        current?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        record?.release()
        tts?.shutdown()
        alive = false
        super.onDestroy()
    }
}
