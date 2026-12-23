package com.davidlang.cameracast

import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView

/**
 * Full-frame copy of the phone's camera preview. No overlay, lens circles, or sync flash.
 */
class CameraPresentation(context: Context, display: Display) : Presentation(context, display) {
    private var image: ImageView? = null
    private var blank: View? = null
    private var frame: Bitmap? = null
    private var phoneCopy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window?.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = FrameLayout(context)
        val picture = ImageView(context)
        picture.scaleType = ImageView.ScaleType.FIT_CENTER
        val cover = View(context)
        cover.setBackgroundColor(Color.BLACK)
        cover.visibility = View.GONE
        val fill = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        )
        root.addView(picture, fill)
        root.addView(cover, FrameLayout.LayoutParams(fill))
        setContentView(root)
        image = picture
        blank = cover
        root.viewTreeObserver.addOnGlobalLayoutListener { placePicture() }
    }

    fun setPhoneCopy(on: Boolean) {
        if (phoneCopy == on) return
        phoneCopy = on
        placePicture()
    }

    fun setFrame(bitmap: Bitmap) {
        val previous = frame
        frame = bitmap
        image?.setImageBitmap(bitmap)
        placePicture()
        if (previous != null && previous != bitmap) previous.recycle()
    }

    /** Camera picture: top-right, the bitmap's own aspect, nothing clipped. Phone copy fills the display. */
    private fun placePicture() {
        val picture = image ?: return
        val bmp = frame ?: return
        val parent = picture.parent as? View ?: return
        val fullW = parent.width
        val fullH = parent.height
        if (fullW == 0 || fullH == 0 || bmp.width <= 0 || bmp.height <= 0) return
        val lp = picture.layoutParams as FrameLayout.LayoutParams
        if (phoneCopy) {
            val gravity = Gravity.CENTER
            if (lp.width != fullW || lp.height != fullH || lp.gravity != gravity) {
                lp.width = fullW
                lp.height = fullH
                lp.gravity = gravity
                lp.setMargins(0, 0, 0, 0)
                picture.layoutParams = lp
            }
            return
        }
        val rect = framedPicture(fullW, fullH, bmp.width.toFloat() / bmp.height.toFloat())
        val width = rect.width().coerceAtLeast(1)
        val height = rect.height().coerceAtLeast(1)
        val gravity = Gravity.TOP or Gravity.RIGHT
        if (lp.width != width || lp.height != height || lp.gravity != gravity) {
            lp.width = width
            lp.height = height
            lp.gravity = gravity
            lp.setMargins(0, 0, 0, 0)
            picture.layoutParams = lp
        }
    }

    fun setBlank(on: Boolean) {
        blank?.visibility = if (on) View.VISIBLE else View.GONE
    }

    override fun onStop() {
        image?.setImageBitmap(null)
        frame?.recycle()
        frame = null
        super.onStop()
    }
}
