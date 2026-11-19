# Camera Cast — Design Strategy

**Document type:** Design strategy (requirements, architecture, decisions, risks, open questions).  
**Not in scope for this document:** Source code, Gradle files, or a step-by-step implementation plan.

**Audience:** A planner agent, which writes implementation plans for a coder agent.

**Authoring date:** 2026-11-17 (America/Denver).  
**Updated:** 2026-11-18 — controls fill the leftover band, in more than one column when it is wide enough, not a single 104dp strip. The sync mark is part of the recording session. A presentation display shows the same camera preview, and the overlay says whether a TV has its own picture, a copy of the phone, or no separate picture. The phone picture does not shrink for the controls. Help and About are separate screens. AirPlay and HDMI session audio stay deferred.  
**Product owner:** David Lang.

---

## 1. Purpose and product summary

Camera Cast is a native Android app. The display name is Camera Cast. The application id is `com.davidlang.cameracast`. This checkout, the `master` branch of camera-streaming, is the repository.

The app:

1. Shows an immersive camera preview with no controls until the person asks for them.
2. Records one movie at a time. The file is the camera, not a picture of the screen, so overlay controls and lens-limit circles are not in the movie.
3. Lets the person pause without dropping time from the file. The pause is blank and silent. The phone preview stays live unless the blank-screen setting is on and no presentation is showing.
4. Offers zoom, other rear lenses, and front or back camera from the overlay. The back main camera is the default.
5. Shows that same camera preview on a presentation display when Android provides one, and says honestly what a TV is showing when it does not.

English is the only language for now. User-visible sentences and the bundled manual are English. Help is a list of tips. About shows the version and the licenses. Neither is the manual. They have no translate action.

The sync mark is part of recording. Cast, Miracast, and Presentation are part of the app. AirPlay and HDMI session audio stay deferred. Recording does not depend on a TV being connected.

---

## 2. Goals and non-goals

### 2.1 Goals

- Run on Android 6 (API 23) and target a current Play SDK (API 36).
- Immersive preview. The screen stays on during preview and recording.
- One Gallery-visible movie per start. The next start creates a new file.
- Pause keeps the timeline. The paused span is one black frame held for the whole pause, and the audio in that span is silent.
- Record audio on by default. If the microphone is denied, record video anyway and warn once. The finished movie still has an audio track that contains the sync mark.
- A recording plays one sync chirp and flashes the screen white after the file clock is running. It does not repeat on pause or resume. The volume-bump setting defaults to on.
- Default recording size is the highest size the active camera can record. A setting can lower that cap. The file is not scaled to a TV.
- Landscape lock by default. A setting selects follow-sensor.
- Autofocus is not required. Tap-to-focus is best effort on cameras that can focus.
- A foreground service owns the session so a brief trip to Settings does not drop the camera. On current Android the service uses the camera type, and the microphone type when this take records audio.
- Low storage finalizes before the disk fills. If the screen turns off and the camera is lost, finalize and notify. Battery warnings at 15% and 5% do not stop recording by themselves.
- The notification can pause, resume, and stop, and can open the app.
- When Android provides a presentation display, show the live camera there from the same preview, with no overlay, lens circles, or sync flash. The phone preview keeps its aspect. The controls fill the leftover band, in more than one column when it is wide enough, or sit in one column on top of the picture when full screen is on. Opening the controls does not shrink the phone preview or the presentation.

### 2.2 Non-goals for the recording session

- AirPlay.
- HDMI session audio. The phone speaker remains the sync reference.
- Photo capture, filters, editing, cloud backup, or a second simultaneous camera.

---

## 3. Requirements

| ID | Requirement |
| --- | --- |
| F1 | Launch is preview only, immersive, with no controls. |
| F2 | The screen stays on during preview and recording. |
| F3 | Start creates one MediaStore MP4. Stop finalizes it. The next start creates a new file. |
| F4 | Pause keeps the file clock moving. The paused span is blank and silent. Resume does not chirp. |
| F5 | The file is blank and silent during every pause. The blank-screen setting defaults off. Off, the phone and a presentation both stay live. On, a presentation goes blank and the phone stays live. On, with no presentation, the phone goes blank. |
| F6 | Record audio is on by default. A denied microphone still records video and warns once. The finished movie has one audio track: the microphone when it was recorded, or silence with the digital chirp when it was not. There is no second digital copy mixed into the microphone track. |
| F7 | Quality defaults to the highest size the active camera can record. A setting can lower that cap. The file is not scaled to a TV. |
| F8 | The back main camera is the default. The overlay and Settings can select the front camera. Zoom includes the other rear lenses. |
| F9 | Digital zoom on the current lens works while frames are being written. A facing change, or a lens change that is not seamless inside the current capture, is refused while frames are being written, except the switch gesture and the overlay control. Those insert a short blank silent span, switch, and continue. |
| F10 | At a lens limit, or when another lens would be optically better in the pinch direction, a small circle appears at the left edge for a wider lens and at the right edge for a longer lens. It fades after a few seconds and returns on the next pinch at that limit. It is not a button. It is not drawn into the movie. |
| F11 | Overlay has separate Start, Stop, and Exit, a vertical zoom control, lens and facing choices, Help, Settings, About, and Wireless display. With full screen off, it fills the leftover band (left of the picture in landscape, below it in portrait), not a single 104dp strip. The status lines span that band. The controls flow across as many 104dp columns as fit in the band's width, at least one, and share that width. If the leftover is narrower than one column, the picture shrinks only enough for that one column. With full screen on, the overlay stays one 104dp column on top of the picture. It auto-hides after the number of seconds in settings, default 5, unless automatic hide is off. |
| F12 | Volume Up double-press starts from preview, and pauses or resumes while recording. Volume Up long-press stops and finalizes, and does not start a recording. Volume Up short-press zooms in. Volume Down short-press zooms out. Volume Down long-press toggles the overlay. Volume Down double-press does nothing. |
| F13 | One finger, one tap focuses after the double-tap window, about 300 ms. One finger, two taps shows or hides the overlay and does not focus. Two fingers zoom only. A second finger cancels a pending tap. Two fingers that do not spread do nothing. Three-finger double-tap, with little movement, switches toward the better lens in the last pinch direction. |
| F14 | Landscape lock is the default. A setting selects follow-sensor. The activity stays able to rotate when the setting says so. The service owns the recording so rotation does not abort the file. |
| F15 | Camera permission is required to preview. Microphone permission is requested. Storage write is requested only on API 28 and below. Notifications are requested on API 33 and above. `android.hardware.camera` is required. Autofocus is not required. |
| F16 | The first launch after a new install opens the manual, with an obvious exit. The first time the camera screen is shown, one short popup explains the double-tap, Start, Stop, Exit, and Help, and does not show again. Help is a tip list and can open the manual. About shows the app name, the version, the licenses, and the manual. They have no translate action. |
| F17 | If the screen turns off and the camera is lost, finalize and notify. Low storage finalizes before the disk fills. Battery warnings at 15% and 5% do not stop recording by themselves. |
| F18 | One CameraX preview. When Android provides a presentation display, that same preview is drawn full frame on it, with no overlay, lens circles, or white sync flash. The phone keeps the live image. The phone picture does not shrink when the controls open. Removing the display closes the presentation and does not stop or pause the recording. If the copy cannot be shown, the presentation is closed and the status does not claim a separate picture. |
| F19 | The overlay says which of the four output cases is true: this phone's screen is the picture; the other screen shows the camera; the TV is a copy of this phone; this cable is not showing a separate camera picture. A control opens the system wireless-display or Cast settings through the platform MediaRouter or a settings intent. It does not use the Google Cast SDK. If that intent does not resolve, the status stays on the phone-screen sentence. |
| F20 | A preview-cap setting defaults off. On, and only while a presentation is showing, the preview size follows that display's current mode. The recorded file still uses the recording-size setting. The chirp stays on the phone speaker and is not routed to the external display. |

Gestures in F12 and F13 are the current choice, not a frozen contract. A later plan may change them. Until then, Volume Down double-press does nothing: it is not a mid-class chirp.

---

## 4. Platform baseline

| Setting | Value |
| --- | --- |
| Display name | Camera Cast |
| Application id | `com.davidlang.cameracast` |
| Repository | This checkout |
| Language | English only for now |
| Minimum platform | API 23 |
| Target platform | API 36 |
| Camera | Required. Autofocus not required. |
| Recording owner | Foreground service. Camera type on current Android, plus microphone type when audio is on. |

---

## 5. Architecture

One session owner, a foreground service, holds the camera and the file. The activity shows the preview, the overlay, and settings. It may leave the screen for Settings or the manual without ending a take.

One capture session feeds the preview and the recording while a take is active. Preview alone is bound when nothing is recording. A second preview use case is not bound. The phone shows that preview. A presentation display, when Android provides one, shows a copy of the same preview, full frame, without the overlay, the lens circles, or the sync flash. The saved movie is the camera buffer. Overlay controls, the lens-limit circles, a blanked screen, and the white sync flash are not drawn into the file. The torch, when it flashes with the mark, is the camera torch rather than a composited frame.

Pause does not use a recording pause that removes the gap. The file clock keeps moving. The paused span is blank and silent: one black frame held for the measured pause, and the audio in that span is silent. A lens or facing break that cannot stay inside the current capture uses that same blank span, then continues in the same movie. Finalize produces one MediaStore movie. A pause that is still open when Stop is pressed is included in that movie’s duration. The finished file always has one audio track.

Session preferences and the first-run flag have one store. The activity, the service, and the manual reader read that store after each write. There is no second copy that can diverge.

The manual is bundled in English. The reader’s web-translate actions stay hidden. Help is a tip list. About shows the version and the licenses. The manual reader is separate.

---

## 6. Decisions

### 6.1 Pause

Pause keeps the timeline. The picture in that span is blank and the audio, when the take has any, is silent. Resume does not chirp. The phone stays live during pause so the person can aim, unless the blank-screen setting is on and no presentation is showing. With a presentation showing, that setting blanks the TV and leaves the phone live. The setting defaults off. The file is blank during every pause either way.

### 6.2 Quality and camera

The default size is the highest the active camera can record. A setting lowers the cap. There is no separate ceiling such as 4K, and the file is not scaled to a TV. The back main camera is the default. Front is available from the overlay and from Settings. Other rear lenses are part of zoom. Digital zoom on the current lens continues while frames are being written. A non-seamless lens or facing change during those frames is refused, except the overlay control and the three-finger switch, which insert a short blank silent span and continue.

### 6.3 Controls

The current gesture choice:

- Overlay Start and Stop are separate.
- Volume Up double-press starts, pauses, or resumes. Volume Up long-press stops and does not start a recording.
- Volume Up short-press zooms in. Volume Down short-press zooms out. Volume Down long-press toggles the overlay. Volume Down double-press does nothing.
- One tap focuses after about 300 ms. Two taps toggle the overlay and do not focus. A second finger cancels a pending tap. Two fingers pinch only when the span changes. Three-finger double-tap with little movement switches lens toward the last pinch direction.
- The lens-limit circle is a hint at the left (wider) or right (longer) edge. It is not a button and it is not in the movie.

These gestures are the current choice, not frozen.

### 6.4 Audio and the sync mark

Microphone recording is on by default. If it is denied, the app records video and warns once. The finished movie still has one audio track.

After a recording starts, the phone plays one chirp on the music stream and turns the screen white for the first 80 ms. The torch, when the active camera has one, is on for that same 80 ms. Pause, resume, stop, a lens switch, and Volume Down double-press do not play the chirp.

The chirp is two identical 80 ms logarithmic sweeps from 2 kHz to 6 kHz at 48 kHz, with 200 ms of silence between them. If the volume-bump setting is on and the music volume is below 70 percent, the app raises it to 70 percent for the mark and restores the previous level afterward. The setting defaults to on. `SettingsStore` is the only writer. The activity writes it. The service reads it when a recording starts.

`markOffsetMs` is the milliseconds from the recording Start event to the moment the speaker starts the first sweep. The sidecar stores that estimate. It is not a measured acoustic delay.

When the microphone was recorded, the movie’s audio track is the microphone. The chirp in the file is the one the microphone heard. The app does not mix a second digital copy into that track. When the microphone was not recorded, the track is silence for the whole file except the chirp PCM at `markOffsetMs`. `digitalMark` is true only in that case.

One sidecar JSON is written. On API 29 and above it goes in Movies/Camera Cast next to the movie when that insert works. Otherwise it is under app-specific storage. A failed insert is deleted so only one sidecar remains. The fields are `video`, `displayName`, `versionName` (the same string as the APK), `markOffsetMs`, `wallClockMs`, `micRecorded`, and `digitalMark`.

### 6.5 TV output

Cast, Miracast, and Presentation are part of the app. They are not a second recording path. A missing TV does not drop a recording. Connecting or removing a display does not stop or pause the movie. Overlay chrome is not drawn into the movie or onto the presentation.

The app uses the platform `MediaRouter`, not the Google Cast SDK. A presentation is shown only for a display Android marks as a presentation display. The image is the same CameraX preview as the phone. The presentation is full frame. Opening the controls does not shrink the phone preview or the presentation. With full screen off, the controls fill the leftover band, left of the picture in landscape and below it in portrait, in more than one column when the band is wide enough. With full screen on, they are one column drawn on top of the picture. If the presentation cannot be shown, it is closed and the status does not claim a separate picture.

The overlay status is one of four sentences. No extra display: this phone's screen is the picture. A presentation is showing: the other screen shows the camera. A wireless-display route is selected and there is no presentation: the TV is a copy of this phone. An external display is not a presentation display, or the presentation failed: this cable is not showing a separate camera picture. The overlay control opens the system wireless-display or Cast settings. If that intent does not resolve, the status stays on the phone-screen sentence.

The blank-screen setting defaults off. During pause the file stays blank either way. With the setting on, a presentation goes blank and the phone stays live. With the setting on and no presentation, the phone goes blank, which is also what a copied TV shows.

A separate setting, default off, caps the preview size to the presentation display's current mode while a presentation is showing. It does not change the recorded file. Turning it on with no presentation display does nothing to the preview. The cap is not applied by rebinding during an open take, because that would drop the recording. It applies the next time the preview is bound.

AirPlay stays deferred. It must stay capability-gated so the API 23 app does not load a newer sender, and a missing AirPlay path must not block recording.

HDMI session audio stays deferred. The phone speaker remains the acoustic reference for the sync mark. The chirp is pinned to the built-in speaker. Whether a wired display should also carry session audio is not decided here.

### 6.6 Language

English only for now. The manual ships in English. Help is a tip list. About shows the version and the licenses. They are not the manual. They have no translate action.

### 6.7 Orientation and health

Landscape lock is the default. Follow-sensor is a setting. The recording service keeps the take across rotation.

The screen stays on while the preview or the recording is up. There is no separate wake lock. If the screen turns off and the camera is lost, the file is finalized and the person is notified. Low storage finalizes before the disk fills. Battery warnings at 15% and 5% do not stop the recording by themselves.

---

## 7. Testing strategy

Checks that do not need a camera cover the pause span, the gesture choice, quality selection, the sync chirp, and the TV status choice: the pause length equals the monotonic gap and the blank span equals that gap; a single tap is not a double tap; a second pointer cancels a tap and is a pinch only when the span changes; a three-finger double tap is not a pinch; quality selection returns the highest supported size and honors a lower cap; the chirp is two matching 80 ms logarithmic sweeps from 2 kHz to 6 kHz at 48 kHz with 200 ms of silence between them; the four output sentences match the phone, the separate picture, the wireless copy, and the cable that is not a separate picture; the blank-screen choice is the phone only when no presentation is showing, and the presentation when one is; the preview cap is the display mode only while a presentation is showing and the setting is on. That chirp test does not play audio. A test that only checks that a function was called does not count.

Device checks belong to David: record, pause, and resume on a phone, and confirm the file duration includes the pause and the picture in that span is blank. Also confirm the preview stays live during pause unless the blank-screen setting is on and no presentation is showing, that Volume Up long-press does not start a recording, that a recording plays one chirp from the phone speaker and does not play another on pause or resume, and that a denied microphone still produces a file with an audio track and one warning. With a TV: a Cast mirror shows a copy and the overlay; a USB-C display either shows a separate camera picture or the cable sentence; unplugging does not stop the recording; the presentation has no overlay, lens circles, or white flash; opening the controls does not shrink the phone preview or the TV.

---

## 8. Risks

| Risk | What to do |
| --- | --- |
| A pause API removes the gap from the file | Do not use that API as the timeline. Keep the measured pause as a blank silent span inside one movie. |
| A lens switch drops samples with no gap | Insert the same blank silent span, then continue the same movie. |
| The overlay or the lens circle is captured into the file | Record the camera, not the screen. |
| Storage fills mid-take | Finalize before the disk is full. |
| The screen turns off and the camera closes | Finalize and notify. |
| A display coming or going stops the recording | Do not stop or pause when a display is added or removed. Close the presentation and keep the take. |
| The status claims a TV picture the app is not showing | Say the phone, the copy, or the cable sentence instead. Close a presentation whose copy cannot be shown. |

---

## 9. Resolved and still open

Resolved for this product:

- Display name Camera Cast. Application id `com.davidlang.cameracast`. This checkout is the repo.
- Recording starts from the overlay or from Volume Up double-press. Launch is preview only.
- One movie per start. Pause keeps the timeline as a blank silent span. No chirp on resume. No mid-class chirp. One chirp after recording start, in an audio track even when the microphone is off. The screen flashes white with that chirp. A sidecar stores the mark offset. The volume-bump setting defaults to on.
- Quality defaults to the highest size the active camera can record, with a setting to lower it.
- Landscape lock is the default. Follow-sensor is the other setting.
- Back camera is the default. Front camera comes from the overlay or Settings. Zoom includes other lenses. Autofocus is not required.
- The phone stays live during pause unless the blank-screen setting is on and no presentation is showing. With a presentation, that setting blanks the TV and leaves the phone live. The setting defaults off.
- Cast, Miracast, and Presentation. One preview is shared. The overlay tells the truth about the TV. The preview-cap setting defaults off.
- English only for now.
- Gestures in §6.3 are the current choice, not frozen.

Still later, and not contradictions of the above:

- AirPlay, capability-gated, and HDMI session audio, both deferred.
- Whether distribution is sideload first or Play later. The id and display name above are the ones to use either way.

---

## 10. Build and collaboration practices (mandatory for planner and coder)

These are David’s rules. Implementation plans and code work must follow them; do not “optimize them away.”

1. **Commit before compiling.** The app’s **version number / version name includes the git hash** of the commit being built. That only works if the tree is committed first. Do not compile a dirty tree and stamp a hash that does not describe the sources.
2. **Run all unit tests without stopping at the first failure**, then **report every failure**. Gradle invocations should use `--continue` (or an equivalent that does not abort the test task after one class/method fails). The summary must list every failed test, not just the first.
3. **Scratch, temp, and build caches must never go to `/tmp` on David’s machine.** Point Java/Gradle/Android temp and cache directories at a **project sandbox directory** (for example a `tmp/` or `.sandbox/` folder inside the project, or another path David names). Set this in the repo’s Gradle/CI config or wrapper scripts so a default Gradle run cannot spill into `/tmp`.
4. **No pull requests without David’s explicit permission.** Do not open a PR, a draft PR, or a “helpful” review request on GitHub or elsewhere unless David has asked for that specific PR. Local commits and branches are fine.

---

## 11. Handoff

Plans that follow this document keep the sync mark with the recording session and keep the TV output in §6.5. They do not add AirPlay or HDMI session audio. They keep §10. They do not re-open the resolved decisions in §9.
