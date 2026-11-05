package cl.villagranquiroz.ohm_launcher

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** Foreground QR reader: camera frames stay in memory and only strict Link payloads are returned. */
class LinkQrScannerActivity : Activity() {
    private lateinit var scanner: LinkQrLiveScannerView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val density = resources.displayMetrics.density
        scanner = LinkQrLiveScannerView(this, onResult = { value ->
            setResult(RESULT_OK, Intent().putExtra(EXTRA_LINK_PAIR_QR, value))
            finish()
        }).apply {
            onInvalid = {
                Toast.makeText(this@LinkQrScannerActivity, R.string.invalid_omarchy_link, Toast.LENGTH_SHORT).show()
            }
            onCameraFailed = {
                Toast.makeText(this@LinkQrScannerActivity, R.string.camera_unavailable, Toast.LENGTH_LONG).show()
                finish()
            }
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(0, (32 * density).toInt(), 0, (24 * density).toInt())
        }
        column.addView(TextView(this).apply {
            text = getString(R.string.link_qr_live_hint)
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(16, 20, 16, 20)
        })
        column.addView(scanner, LinearLayout.LayoutParams(-1, 0, 1f))
        column.addView(Button(this).apply {
            setText(android.R.string.cancel)
            setOnClickListener { finish() }
        })
        setContentView(column)
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION)
        }
    }

    override fun onResume() {
        super.onResume()
        scanner.start()
    }

    override fun onPause() {
        scanner.stop()
        super.onPause()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        if (code == CAMERA_PERMISSION) {
            if (grants.firstOrNull() == PackageManager.PERMISSION_GRANTED) scanner.start() else finish()
        }
    }

    companion object {
        const val EXTRA_LINK_PAIR_QR = "link_pair_qr"
        private const val CAMERA_PERMISSION = 42
    }
}
