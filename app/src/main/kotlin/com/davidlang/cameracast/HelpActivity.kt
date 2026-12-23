package com.davidlang.cameracast

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton

class HelpActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_help)
        padForSystemBars(findViewById(R.id.app_bar), findViewById(R.id.content))
        findViewById<MaterialToolbar>(R.id.close).apply {
            title = S("Help")
            navigationContentDescription = S("Close")
            setNavigationOnClickListener { finish() }
        }
        wire(R.id.tip_start, S("Record"), S("The circle starts or resumes. Two bars pause."))
        wire(R.id.tip_stop, S("Stop"), S("The square finishes the movie and stays on the preview."))
        wire(R.id.tip_exit, S("Exit"), S("Exit saves an open movie, then leaves. Exit asks whether to stop a live AirPlay session or a live DLNA stream as well as a wireless cast. If the cast stays on, confirm that it is continuing. A phone-wide mirror keeps showing the phone."))
        wire(R.id.tip_zoom, S("Zoom"), S("-- and ++ zoom faster than - and +. The bar shows the zoom. Each lens keeps zoom on the lens you picked."))
        wire(R.id.tip_lens, S("Lens circle"), S("A circle at the edge means another lens when rear lenses are one camera. Each lens hides the circles."))
        wire(
            R.id.tip_cameras,
            S("Cameras"),
            S("Advanced cameras is off until you turn it on. The button then opens a list or cycles. A plugged-in USB video camera is in that list, and the permission prompt appears when you pick it. The chirp file is unchanged."),
        )
        wire(
            R.id.tip_wireless,
            S("Cast"),
            S("Cast opens a list of this phone and the receivers this phone can already reach, including AirPlay and DLNA TVs. A Cast or Miracast route that only copies the phone says so. The other screen shows the camera unless Settings asks for a copy of this phone. Some TVs cannot play the live stream."),
        )
        wire(
            R.id.tip_chromecast,
            S("Chromecast setup"),
            S("Chromecast setup is in Settings. Stay on the Chromecast setup network when Android warns that it has no internet. You can rename the Chromecast, join a Wi-Fi network, and forget a saved network. If a rename drops the setup network, reconnect to the renamed network and continue."),
        )
        wire(
            R.id.tip_mics,
            S("Microphones"),
            S("The movie uses one microphone you choose. Record other microphones saves each extra one as its own file, named with the take. HDMI, a presentation, AirPlay, and DLNA play that same microphone. Record audio off silences the movie and the TV. The chirp stays on the phone speaker."),
        )
        wire(
            R.id.tip_thermal,
            S("Thermal camera"),
            S("A thermal camera shows a colour picture with a scale and a crosshair. A tap moves the crosshair. It does not focus. Save raw temperatures also keeps the temperatures in a file."),
        )
        wire(R.id.tip_manual, S("Full manual"), S("The full manual has the rest of the instructions."))
        findViewById<MaterialButton>(R.id.open_manual).apply {
            text = S("Open the manual")
            setOnClickListener { startActivity(Intent(this@HelpActivity, ManualActivity::class.java)) }
        }
    }

    private fun wire(id: Int, label: String, sentence: String) {
        val card = findViewById<View>(id)
        card.findViewById<TextView>(R.id.tip_title).text = label
        card.findViewById<TextView>(R.id.tip_body).text = sentence
    }
}
