package com.example.koru

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout

class MainActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (TranslatorService.alive) { finish(); return }
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS), 1)
        val btn = Button(this).apply { text = "Запустить панель перевода" }
        setContentView(LinearLayout(this).apply { addView(btn) })
        btn.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")))
            } else {
                val m = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                startActivityForResult(m.createScreenCaptureIntent(), 100)
            }
        }
    }

    override fun onActivityResult(req: Int, code: Int, data: Intent?) {
        if (req == 100 && code == RESULT_OK && data != null) {
            startForegroundService(Intent(this, TranslatorService::class.java)
                .putExtra("code", code).putExtra("data", data))
            finish()
        }
    }
}
