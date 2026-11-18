package com.davidlang.cameracast

import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Display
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window?.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = FrameLayout(context)
        val picture = ImageView(context)
        picture.scaleType = ImageView.ScaleType.CENTER_CROP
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
    }

    fun setFrame(bitmap: Bitmap) {
        val previous = frame
        frame = bitmap
        image?.setImageBitmap(bitmap)
        if (previous != null && previous != bitmap) previous.recycle()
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
