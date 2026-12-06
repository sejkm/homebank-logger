package sk.homebanklogger.ui

import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import com.journeyapps.barcodescanner.CaptureManager
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import sk.homebanklogger.R

class HomebankCaptureActivity : Activity() {
    private lateinit var barcodeView: DecoratedBarcodeView
    private lateinit var capture: CaptureManager
    private var torchButton: ImageButton? = null
    private var torchEnabled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        barcodeView = DecoratedBarcodeView(this)
        val scannerLayout = FrameLayout(this).apply {
            addView(barcodeView, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ))
        }
        if (packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)) {
            barcodeView.setTorchListener(object : DecoratedBarcodeView.TorchListener {
                override fun onTorchOn() = updateTorchButton(true)
                override fun onTorchOff() = updateTorchButton(false)
            })
            torchButton = ImageButton(this).apply {
                setImageResource(R.drawable.ic_flashlight_homebank)
                scaleType = ImageView.ScaleType.CENTER
                setPadding(dp(13), dp(13), dp(13), dp(13))
                background = torchBackground(false)
                contentDescription = "Turn flashlight on"
                setOnClickListener {
                    if (torchEnabled) barcodeView.setTorchOff() else barcodeView.setTorchOn()
                }
            }
            scannerLayout.addView(torchButton, FrameLayout.LayoutParams(dp(54), dp(54), Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM).apply {
                setMargins(0, dp(18), 0, dp(76))
            })
        }
        setContentView(scannerLayout)
        capture = CaptureManager(this, barcodeView)
        capture.initializeFromIntent(intent, savedInstanceState)
        capture.decode()
    }

    private fun updateTorchButton(enabled: Boolean) {
        torchEnabled = enabled
        torchButton?.apply {
            setColorFilter(if (enabled) COLOR_TORCH_ON else Color.WHITE)
            background = torchBackground(enabled)
            contentDescription = if (enabled) "Turn flashlight off" else "Turn flashlight on"
        }
    }

    private fun torchBackground(enabled: Boolean): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(if (enabled) 0xCC3D4541.toInt() else 0xA61F2522.toInt())
        setStroke(dp(1), if (enabled) COLOR_TORCH_ON else 0x99FFFFFF.toInt())
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onResume() {
        super.onResume()
        capture.onResume()
    }

    override fun onPause() {
        capture.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        capture.onDestroy()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        capture.onSaveInstanceState(outState)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        capture.onDestroy()
        super.onBackPressed()
    }

    companion object {
        private const val COLOR_TORCH_ON = 0xFFFFD54F.toInt()
    }
}
