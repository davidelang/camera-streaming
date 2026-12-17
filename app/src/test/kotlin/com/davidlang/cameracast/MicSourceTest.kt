package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MicSourceTest {
    private val phone = MicInput("3", "Phone microphone", builtin = true)
    private val headset = MicInput("7", "Wired headset", builtin = false)
    private val inputs = listOf(phone, headset)

    @Test
    fun defaultIsTheBuiltInMic() {
        val movie = resolveMovieMic("", usbAudioOpen = false, inputs)
        assertTrue(movie.builtin)
        assertTrue(movie.chirpInTrack)
        assertFalse(movie.usb)
        assertFalse(movie.fallback)
        assertEquals(0, movie.deviceId)
        val route = routeAudio(
            recordSetting = true,
            phoneMicAllowed = true,
            explicit = "",
            multiMic = false,
            extraIds = listOf("7"),
            usbAudioOpen = false,
            inputs = inputs,
            usbLabel = "USB camera",
        )
        assertTrue(route.mic)
        assertFalse(route.usbAudio)
        assertTrue(route.chirpInTrack)
        assertTrue(route.extras.isEmpty())
    }

    @Test
    fun defaultIsUsbWhenThatAudioIsOpen() {
        val movie = resolveMovieMic("", usbAudioOpen = true, inputs)
        assertTrue(movie.usb)
        assertFalse(movie.builtin)
        assertFalse(movie.chirpInTrack)
        assertEquals(MIC_USB, movie.id)
        val choices = micChoices(inputs, usbOpen = true, usbLabel = "USB camera")
        assertTrue(choices.any { it.id == MIC_USB })
        assertFalse(micChoices(inputs, usbOpen = false, usbLabel = "USB camera").any { it.usb })
    }

    @Test
    fun explicitChoiceOverridesUsb() {
        val movie = resolveMovieMic("7", usbAudioOpen = true, inputs)
        assertEquals("7", movie.id)
        assertEquals(7, movie.deviceId)
        assertFalse(movie.usb)
        assertFalse(movie.builtin)
        assertFalse(movie.chirpInTrack)
        val phoneChoice = resolveMovieMic("3", usbAudioOpen = true, inputs)
        assertTrue(phoneChoice.builtin)
        assertTrue(phoneChoice.chirpInTrack)
        assertFalse(phoneChoice.usb)
        val missing = resolveMovieMic("missing", usbAudioOpen = false, inputs)
        assertTrue(missing.fallback)
        assertTrue(missing.builtin)
        assertTrue(missing.chirpInTrack)
    }

    @Test
    fun multiMicExtrasExcludeTheMovieSource() {
        val onUsb = routeAudio(
            recordSetting = true,
            phoneMicAllowed = true,
            explicit = "",
            multiMic = true,
            extraIds = listOf("3", "7", MIC_USB),
            usbAudioOpen = true,
            inputs = inputs,
            usbLabel = "USB camera",
        )
        assertTrue(onUsb.usbAudio)
        assertEquals(listOf("3", "7"), onUsb.extras.map { it.id })
        assertTrue(onUsb.extras.none { it.usb })
        val onPhone = routeAudio(
            recordSetting = true,
            phoneMicAllowed = true,
            explicit = "",
            multiMic = true,
            extraIds = listOf("3", "7", MIC_USB),
            usbAudioOpen = false,
            inputs = inputs,
            usbLabel = "USB camera",
        )
        assertTrue(onPhone.mic)
        assertEquals(listOf("7"), onPhone.extras.map { it.id })
        assertEquals(listOf("USB camera"), onPhone.skipped)
        val off = routeAudio(
            recordSetting = true,
            phoneMicAllowed = true,
            explicit = "7",
            multiMic = false,
            extraIds = listOf("3", MIC_USB),
            usbAudioOpen = true,
            inputs = inputs,
            usbLabel = "USB camera",
        )
        assertTrue(off.extras.isEmpty())
        val silent = routeAudio(
            recordSetting = false,
            phoneMicAllowed = true,
            explicit = "",
            multiMic = true,
            extraIds = listOf("7", MIC_USB),
            usbAudioOpen = true,
            inputs = inputs,
            usbLabel = "USB camera",
        )
        assertFalse(silent.mic)
        assertFalse(silent.usbAudio)
        assertTrue(silent.extras.isEmpty())
    }

    @Test
    fun extraWavIsMono48kAndNotAMoviePart() {
        val stereo = shortArrayOf(10, 30, 100, 300)
        val mono = toMono48k(stereo, channels = 2, rate = 48_000)
        assertEquals(2, mono.size)
        assertEquals(20.toShort(), mono[0])
        assertEquals(200.toShort(), mono[1])
        val header = pcmWavHeader(0)
        assertEquals(44, header.size)
        assertEquals("RIFF", String(header, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(header, 8, 4, Charsets.US_ASCII))
        assertEquals(48_000, header[24].toInt() and 0xFF or ((header[25].toInt() and 0xFF) shl 8))
        assertEquals(1, header[22].toInt() and 0xFF)
        assertEquals(16, header[34].toInt() and 0xFF)
        assertEquals("Take-20261216-120000-mic-01.wav", micWavFileName("Take", "20261216-120000", 1))
        val part = OtioPart(
            fileName = "Take-20261216-120000-01.mp4",
            durationUs = 2_000_000L,
            startOfDayUs = 0L,
            gapBeforeUs = 0L,
            lost = false,
            lostReason = null,
            markers = emptyList(),
            frameRate = 30,
        )
        val otio = buildOtio(
            "Take-20261216-120000",
            listOf(part),
            "Take-20261216-120000-sync.wav",
            0L,
            true,
            0L,
            mics = listOf(OtioMicFile("Take-20261216-120000-mic-01.wav", 2_000_000L, "Wired headset")),
        )
        assertTrue(otio.contains("Take-20261216-120000-mic-01.wav"))
        assertTrue(otio.contains("../../Movies/Camera%20Cast/Take-20261216-120000-01.mp4"))
        assertFalse(otio.contains("Take-20261216-120000-mic-01.mp4"))
    }
}
