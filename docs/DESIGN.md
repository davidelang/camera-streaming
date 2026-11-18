# Camera Cast — Design Strategy

**Document type:** Design strategy (requirements, architecture, decisions, risks, open questions).  
**Not in scope for this document:** Source code, Gradle files, or a step-by-step implementation plan.

**Audience:** A planner agent, which writes implementation plans for a coder agent.

**Authoring date:** 2026-11-17 (America/Denver).  
**Updated:** 2026-11-18 — the sync mark is part of the recording session: one chirp and a white flash after start, a sidecar, and a volume bump. Cast, Miracast, and Presentation are later work. AirPlay and HDMI session audio stay deferred.  
**Product owner:** David Lang.

---

## 1. Purpose and product summary

Camera Cast is a native Android app. The display name is Camera Cast. The application id is `com.davidlang.cameracast`. This checkout, the `master` branch of camera-streaming, is the repository.

The app:

1. Shows an immersive camera preview with no controls until the person asks for them.
2. Records one movie at a time. The file is the camera, not a picture of the screen, so overlay controls and lens-limit circles are not in the movie.
3. Lets the person pause without dropping time from the file. The pause is blank and silent. The phone preview stays live unless the blank-screen setting is on.
4. Offers zoom, other rear lenses, and front or back camera from the overlay. The back main camera is the default.

English is the only language for now. User-visible sentences and the bundled manual are English. Help and About open the full manual. They have no translate action.

The sync mark is part of recording. Cast, Miracast, and Presentation are later work. AirPlay and HDMI session audio stay deferred. Recording does not depend on a TV being connected.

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

### 2.2 Non-goals for the recording session

- Cast, Miracast, HDMI, Presentation, and AirPlay.
- Photo capture, filters, editing, cloud backup, or a second simultaneous camera.

---

## 3. Requirements

| ID | Requirement |
| --- | --- |
| F1 | Launch is preview only, immersive, with no controls. |
| F2 | The screen stays on during preview and recording. |
| F3 | Start creates one MediaStore MP4. Stop finalizes it. The next start creates a new file. |
| F4 | Pause keeps the file clock moving. The paused span is blank and silent. Resume does not chirp. |
| F5 | The phone preview stays live during pause. The blank-screen setting blanks the phone preview. The file is blank during every pause either way. |
| F6 | Record audio is on by default. A denied microphone still records video and warns once. The finished movie has one audio track: the microphone when it was recorded, or silence with the digital chirp when it was not. There is no second digital copy mixed into the microphone track. |
| F7 | Quality defaults to the highest size the active camera can record. A setting can lower that cap. The file is not scaled to a TV. |
| F8 | The back main camera is the default. The overlay and Settings can select the front camera. Zoom includes the other rear lenses. |
| F9 | Digital zoom on the current lens works while frames are being written. A facing change, or a lens change that is not seamless inside the current capture, is refused while frames are being written, except the switch gesture and the overlay control. Those insert a short blank silent span, switch, and continue. |
| F10 | At a lens limit, or when another lens would be optically better in the pinch direction, a small circle appears at the left edge for a wider lens and at the right edge for a longer lens. It fades after a few seconds and returns on the next pinch at that limit. It is not a button. It is not drawn into the movie. |
| F11 | Overlay has separate Start and Stop, a zoom control, lens and facing choices, and Help. It auto-hides after a few seconds. |
| F12 | Volume Up double-press starts from preview, and pauses or resumes while recording. Volume Up long-press stops and finalizes, and does not start a recording. Volume Up short-press zooms in. Volume Down short-press zooms out. Volume Down long-press toggles the overlay. Volume Down double-press does nothing. |
| F13 | One finger, one tap focuses after the double-tap window, about 300 ms. One finger, two taps shows or hides the overlay and does not focus. Two fingers zoom only. A second finger cancels a pending tap. Two fingers that do not spread do nothing. Three-finger double-tap, with little movement, switches toward the better lens in the last pinch direction. |
| F14 | Landscape lock is the default. A setting selects follow-sensor. The activity stays able to rotate when the setting says so. The service owns the recording so rotation does not abort the file. |
| F15 | Camera permission is required to preview. Microphone permission is requested. Storage write is requested only on API 28 and below. Notifications are requested on API 33 and above. `android.hardware.camera` is required. Autofocus is not required. |
| F16 | The first launch after a new install opens the manual, with an obvious exit. Overlay Help tells how to start, stop, zoom, switch camera, and open Settings, About, and the manual. Help and About open the full manual and have no translate action. |
| F17 | If the screen turns off and the camera is lost, finalize and notify. Low storage finalizes before the disk fills. Battery warnings at 15% and 5% do not stop recording by themselves. |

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

One capture session feeds the preview and the recording while a take is active. Preview alone is bound when nothing is recording. The saved movie is the camera buffer. Overlay controls, the lens-limit circles, a blanked phone preview, and the white sync flash are not drawn into the file. The torch, when it flashes with the mark, is the camera torch rather than a composited frame.

Pause does not use a recording pause that removes the gap. The file clock keeps moving. The paused span is blank and silent: one black frame held for the measured pause, and the audio in that span is silent. A lens or facing break that cannot stay inside the current capture uses that same blank span, then continues in the same movie. Finalize produces one MediaStore movie. A pause that is still open when Stop is pressed is included in that movie’s duration. The finished file always has one audio track.

Session preferences and the first-run flag have one store. The activity, the service, and the manual reader read that store after each write. There is no second copy that can diverge.

The manual is bundled in English. The reader’s web-translate actions stay hidden. Help and About open that same manual.

---

## 6. Decisions

### 6.1 Pause

Pause keeps the timeline. The picture in that span is blank and the audio, when the take has any, is silent. Resume does not chirp. The phone stays live during pause so the person can aim. The blank-screen setting blanks the phone preview. The file is blank during every pause either way.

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

### 6.5 Later outputs

Cast, Miracast, and Presentation are later work. They are not part of the recording session. When they exist, they still must not drop a recording because a TV is missing, and they must not put overlay chrome into the movie.

AirPlay stays deferred. It must stay capability-gated so the API 23 app does not load a newer sender, and a missing AirPlay path must not block recording.

HDMI session audio stays deferred. The phone speaker remains the acoustic reference for the sync mark. Whether a wired display should also carry session audio is not decided here.

A later Presentation must not change the file: every pause in the movie stays blank and silent. The phone preview stays live during pause unless the blank-screen setting is on, and that setting blanks the phone preview.

### 6.6 Language

English only for now. The manual ships in English. Help and About open the full manual and have no translate action.

### 6.7 Orientation and health

Landscape lock is the default. Follow-sensor is a setting. The recording service keeps the take across rotation.

The screen stays on while the preview or the recording is up. There is no separate wake lock. If the screen turns off and the camera is lost, the file is finalized and the person is notified. Low storage finalizes before the disk fills. Battery warnings at 15% and 5% do not stop the recording by themselves.

---

## 7. Testing strategy

Checks that do not need a camera cover the pause span, the gesture choice, quality selection, and the sync chirp: the pause length equals the monotonic gap and the blank span equals that gap; a single tap is not a double tap; a second pointer cancels a tap and is a pinch only when the span changes; a three-finger double tap is not a pinch; quality selection returns the highest supported size and honors a lower cap; the chirp is two matching 80 ms logarithmic sweeps from 2 kHz to 6 kHz at 48 kHz with 200 ms of silence between them. That chirp test does not play audio. A test that only checks that a function was called does not count.

Device checks belong to David: record, pause, and resume on a phone, and confirm the file duration includes the pause and the picture in that span is blank. Also confirm the preview stays live during pause unless the blank-screen setting is on, that Volume Up long-press does not start a recording, that a recording plays one chirp and does not play another on pause or resume, and that a denied microphone still produces a file with an audio track and one warning.

---

## 8. Risks

| Risk | What to do |
| --- | --- |
| A pause API removes the gap from the file | Do not use that API as the timeline. Keep the measured pause as a blank silent span inside one movie. |
| A lens switch drops samples with no gap | Insert the same blank silent span, then continue the same movie. |
| The overlay or the lens circle is captured into the file | Record the camera, not the screen. |
| Storage fills mid-take | Finalize before the disk is full. |
| The screen turns off and the camera closes | Finalize and notify. |
| Someone expects a Cast button or a TV picture in this stage | Those are later work. The sync mark is part of recording. Do not ship a TV output here. |

---

## 9. Resolved and still open

Resolved for this product:

- Display name Camera Cast. Application id `com.davidlang.cameracast`. This checkout is the repo.
- Recording starts from the overlay or from Volume Up double-press. Launch is preview only.
- One movie per start. Pause keeps the timeline as a blank silent span. No chirp on resume. No mid-class chirp. One chirp after recording start, in an audio track even when the microphone is off. The screen flashes white with that chirp. A sidecar stores the mark offset. The volume-bump setting defaults to on.
- Quality defaults to the highest size the active camera can record, with a setting to lower it.
- Landscape lock is the default. Follow-sensor is the other setting.
- Back camera is the default. Front camera comes from the overlay or Settings. Zoom includes other lenses. Autofocus is not required.
- The phone stays live during pause. The blank-screen setting blanks the phone preview.
- English only for now.
- Gestures in §6.3 are the current choice, not frozen.

Still later, and not contradictions of the above:

- Cast, Miracast, and Presentation.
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

Plans that follow this document keep the sync mark with the recording session. They do not add Cast, Miracast, HDMI, Presentation, or AirPlay. They keep §10. They do not re-open the resolved decisions in §9.
