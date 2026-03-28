package com.whiteboard.palm

import android.content.ContentValues
import android.graphics.Color
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.whiteboard.palm.databinding.ActivityMainBinding
import java.io.IOException

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    // Pen colours available in the palette
    private val palette = listOf(
        Color.BLACK,
        Color.rgb(30, 30, 200),   // blue
        Color.rgb(200, 30, 30),   // red
        Color.rgb(30, 150, 30),   // green
        Color.rgb(180, 0, 180),   // purple
        Color.rgb(200, 100, 0),   // orange
    )
    private var selectedColorIndex = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupFullscreen()
        setupToolbar()
        setupColorPalette()
        setupEraserSizeBar()
        setupPalmIndicator()
    }

    // ── fullscreen ────────────────────────────────────────────────────────────

    private fun setupFullscreen() {
        window.insetsController?.let { controller ->
            controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            controller.systemBarsBehavior =
                WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    // ── toolbar buttons ───────────────────────────────────────────────────────

    private fun setupToolbar() {
        with(binding) {
            btnPen.setOnClickListener {
                whiteboard.drawMode = WhiteboardView.DrawMode.PEN
                highlightTool(btnPen)
                showEraserBar(false)
            }

            btnEraser.setOnClickListener {
                whiteboard.drawMode = WhiteboardView.DrawMode.ERASER
                highlightTool(btnEraser)
                showEraserBar(true)
            }

            btnUndo.setOnClickListener { whiteboard.undo() }

            btnClear.setOnClickListener {
                whiteboard.clearAll()
                Toast.makeText(this@MainActivity, R.string.cleared, Toast.LENGTH_SHORT).show()
            }

            btnSave.setOnClickListener { saveBitmapToGallery() }

            // Default: pen selected
            highlightTool(btnPen)
        }
    }

    private fun highlightTool(selected: View) {
        listOf(binding.btnPen, binding.btnEraser).forEach { btn ->
            btn.isSelected = (btn == selected)
        }
    }

    private fun showEraserBar(visible: Boolean) {
        binding.eraserSizePanel.visibility = if (visible) View.VISIBLE else View.GONE
    }

    // ── colour palette ────────────────────────────────────────────────────────

    private fun setupColorPalette() {
        val swatches = listOf(
            binding.color0,
            binding.color1,
            binding.color2,
            binding.color3,
            binding.color4,
            binding.color5,
        )
        swatches.forEachIndexed { i, swatch ->
            swatch.setBackgroundColor(palette[i])
            swatch.setOnClickListener {
                selectedColorIndex = i
                whiteboard.penColor = palette[i]
                whiteboard.drawMode = WhiteboardView.DrawMode.PEN
                highlightTool(binding.btnPen)
                showEraserBar(false)
                swatches.forEach { s -> s.isSelected = false }
                swatch.isSelected = true
            }
        }
        swatches[0].isSelected = true
    }

    // ── eraser size seekbar ───────────────────────────────────────────────────

    private fun setupEraserSizeBar() {
        val density = resources.displayMetrics.density
        val min = WhiteboardView.MIN_ERASER_RADIUS_DP.toInt()
        val max = WhiteboardView.MAX_ERASER_RADIUS_DP.toInt()
        val default = WhiteboardView.DEFAULT_ERASER_RADIUS_DP.toInt()

        binding.seekEraserSize.min = min
        binding.seekEraserSize.max = max
        binding.seekEraserSize.progress = default

        binding.seekEraserSize.setOnSeekBarChangeListener(object :
            SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                binding.whiteboard.eraserRadiusPx = progress * density
                binding.tvEraserSize.text = "${progress}dp"
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })

        binding.tvEraserSize.text = "${default}dp"
    }

    // ── palm indicator ────────────────────────────────────────────────────────

    private fun setupPalmIndicator() {
        binding.whiteboard.onPalmActiveListener = { active ->
            runOnUiThread {
                binding.palmIndicatorBadge.visibility = if (active) View.VISIBLE else View.GONE
            }
        }
    }

    // ── save to gallery ───────────────────────────────────────────────────────

    private fun saveBitmapToGallery() {
        val bmp = binding.whiteboard.getBitmap()
        val filename = "Whiteboard_${System.currentTimeMillis()}.png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, filename)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/PalmWhiteboard")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        try {
            uri?.let {
                contentResolver.openOutputStream(it)?.use { out ->
                    bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                }
                Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
            }
        } catch (e: IOException) {
            Toast.makeText(this, R.string.save_failed, Toast.LENGTH_SHORT).show()
        } finally {
            bmp.recycle()
        }
    }
}
