package vn.medipass.android

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.setPadding
import androidx.fragment.app.FragmentActivity
import java.io.File

class LicensePdfActivity : FragmentActivity() {
    private lateinit var renderer: PdfRenderer
    private lateinit var descriptor: ParcelFileDescriptor
    private lateinit var image: ImageView
    private lateinit var pageLabel: TextView
    private lateinit var source: File
    private var pageIndex = 0
    private var bitmap: Bitmap? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        source = File(intent.getStringExtra(EXTRA_PATH) ?: run {
            finish()
            return
        })
        if (!source.isFile) {
            finish()
            return
        }
        try {
            descriptor = ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(descriptor)
            if (renderer.pageCount == 0) {
                finish()
                return
            }
            showPage()
        } catch (_: Exception) {
            finish()
        }
    }

    private fun showPage() {
        val page = renderer.openPage(pageIndex)
        val scale = minOf(1f, 1600f / page.width, 1600f / page.height)
        val rendered = Bitmap.createBitmap(
            (page.width * scale).toInt().coerceAtLeast(1),
            (page.height * scale).toInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888
        )
        rendered.eraseColor(Color.WHITE)
        page.render(rendered, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        page.close()
        bitmap?.recycle()
        bitmap = rendered

        image = ImageView(this).apply {
            setImageBitmap(rendered)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.rgb(235, 239, 237))
        }
        pageLabel = TextView(this).apply {
            text = "Trang ${pageIndex + 1} / ${renderer.pageCount}"
            textSize = 14f
            setTextColor(Color.DKGRAY)
            gravity = android.view.Gravity.CENTER
        }
        val previous = Button(this).apply {
            text = "Trước"
            isEnabled = pageIndex > 0
            setOnClickListener {
                if (pageIndex > 0) {
                    pageIndex--
                    showPage()
                }
            }
        }
        val next = Button(this).apply {
            text = "Tiếp"
            isEnabled = pageIndex < renderer.pageCount - 1
            setOnClickListener {
                if (pageIndex < renderer.pageCount - 1) {
                    pageIndex++
                    showPage()
                }
            }
        }
        val footer = LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER
            addView(previous)
            addView(pageLabel, LinearLayout.LayoutParams(0, -2, 1f))
            addView(next)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12)
            addView(image, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(footer, LinearLayout.LayoutParams(-1, -2))
        }
        setContentView(root)
    }

    override fun onDestroy() {
        bitmap?.recycle()
        if (::renderer.isInitialized) renderer.close()
        if (::descriptor.isInitialized) descriptor.close()
        if (::source.isInitialized) source.delete()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PATH = "vn.medipass.android.LICENSE_PDF_PATH"
    }
}
