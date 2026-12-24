package com.davidlang.cameracast

/** DLNA carries the movie microphone only while the stream is up and Record audio is on. */
fun dlnaMicrophoneOn(dlnaLive: Boolean, recordAudio: Boolean): Boolean =
    dlnaLive && recordAudio

/**
 * DLNA opens the movie microphone itself only while preview owns that microphone.
 * An opening take takes the microphone first, so the movie can open it.
 */
fun dlnaCaptureOwn(
    microphoneOn: Boolean,
    openingTake: Boolean,
    takeAssigned: Boolean,
    movieUsb: Boolean,
): Boolean = microphoneOn && !openingTake && !takeAssigned && !movieUsb

/** SOAP failed, or the renderer never fetched the stream. Recording stays up. */
fun dlnaFailedPlay(soapOk: Boolean, fetched: Boolean): Boolean = !soapOk || !fetched

/**
 * A stale connect sends AVTransport Stop only when the current session is not
 * starting or playing that same renderer. The current session's own stop still
 * sends Stop when the person leaves that renderer. A failed play clears the
 * current renderer, so a later stale Play may Stop.
 */
fun dlnaStaleConnectMayStop(staleRendererId: String, currentRendererId: String): Boolean =
    currentRendererId != staleRendererId

/**
 * A halt Stop reaches the renderer being left unless the current session has
 * already claimed SOAP control of that same renderer. Re-picking that renderer
 * still Stops when the new connect has not claimed control, so a failed
 * reconnect cannot leave the old stream playing.
 */
fun dlnaHaltMayStop(
    leavingRendererId: String,
    currentRendererId: String,
    currentSessionHasControl: Boolean,
): Boolean = currentRendererId != leavingRendererId || !currentSessionHasControl

/**
 * Main-thread DLNA start and stop return without waiting for SOAP.
 * SetURI, Play, and Stop run on the IO scope after that halt has returned.
 */
fun dlnaHaltWaitsOnSoap(): Boolean = false

/** Keep a discovered renderer only when its description shows it can play video. */
fun dlnaKeepRenderer(playsVideo: Boolean): Boolean = playsVideo

/** Unknown video capability stays out. A renderer is kept only when video is confirmed. */
fun dlnaConfirmedVideo(xmlVideo: Boolean?, sinkVideo: Boolean?): Boolean =
    xmlVideo ?: sinkVideo ?: false
