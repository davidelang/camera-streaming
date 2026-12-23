package com.davidlang.cameracast

/** Camera picture on the other screen. Missing or unknown values keep this default. */
const val PICTURE_CAMERA = "camera"

/** Copy of the phone screen on a presentation. */
const val PICTURE_PHONE = "phone"

fun defaultPictureChoice(): String = PICTURE_CAMERA

fun canonicalPictureChoice(raw: String?): String =
    if (raw == PICTURE_PHONE) PICTURE_PHONE else PICTURE_CAMERA

fun pictureCopiesPhone(choice: String): Boolean = canonicalPictureChoice(choice) == PICTURE_PHONE

enum class ReceiverKind { Phone, Route, Display, AirPlay, Dlna }

/** Session choice. Not a preference. */
data class ReceiverChoice(
    val kind: ReceiverKind,
    val id: String = "",
)

fun phoneReceiver(): ReceiverChoice = ReceiverChoice(ReceiverKind.Phone)

/** One remote screen at a time. The new choice replaces the previous one. */
fun chooseReceiver(previous: ReceiverChoice, next: ReceiverChoice): ReceiverChoice = next

fun receiverStopped(previous: ReceiverChoice, next: ReceiverChoice): Boolean =
    previous != next && previous.kind != ReceiverKind.Phone

data class DetectedRoute(
    val id: String,
    val name: String,
    val presentationDisplayId: Int?,
)

data class DetectedDisplay(
    val id: Int,
    val name: String,
    val presentation: Boolean,
)

data class DetectedAirPlay(
    val id: String,
    val name: String,
)

data class ListedReceiver(
    val choice: ReceiverChoice,
    val name: String,
    val copiesPhone: Boolean,
)

/**
 * This phone, each live-video route, then each presentation or HDMI display
 * that is not already the presentation of a listed route.
 */
fun listedReceivers(
    routes: List<DetectedRoute>,
    displays: List<DetectedDisplay>,
    airplay: List<DetectedAirPlay> = emptyList(),
    airPlayAvailable: Boolean = false,
    pictureCopiesPhone: Boolean = false,
    dlna: List<DetectedDlna> = emptyList(),
): List<ListedReceiver> {
    val out = ArrayList<ListedReceiver>()
    out.add(ListedReceiver(phoneReceiver(), "", copiesPhone = false))
    val covered = HashSet<Int>()
    for (route in routes) {
        val presentationId = route.presentationDisplayId
        if (presentationId != null) covered.add(presentationId)
        out.add(
            ListedReceiver(
                ReceiverChoice(ReceiverKind.Route, route.id),
                route.name,
                copiesPhone = presentationId == null,
            ),
        )
    }
    for (display in displays) {
        if (display.id in covered) continue
        out.add(
            ListedReceiver(
                ReceiverChoice(ReceiverKind.Display, display.id.toString()),
                display.name,
                copiesPhone = !display.presentation,
            ),
        )
    }
    if (airPlayAvailable) {
        for (device in airplay) {
            out.add(
                ListedReceiver(
                    ReceiverChoice(ReceiverKind.AirPlay, device.id),
                    device.name,
                    copiesPhone = pictureCopiesPhone,
                ),
            )
        }
    }
    for (device in dlna) {
        out.add(
            ListedReceiver(
                ReceiverChoice(ReceiverKind.Dlna, device.id),
                device.name,
                copiesPhone = pictureCopiesPhone,
            ),
        )
    }
    return out
}
