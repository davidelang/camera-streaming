# Camera Cast — Design Strategy

**Document type:** Design strategy (requirements, architecture, decisions, risks, open questions).  
**Not in scope for this document:** Source code, Gradle files, or a step-by-step implementation plan.

**Audience:** A planner agent, which writes implementation plans for a coder agent.

**Authoring date:** 2026-11-17 (America/Denver).  
**Updated:** 2026-11-18 — controls fill the leftover band, in more than one column when it is wide enough, not a single 104dp strip. The sync mark is part of the recording session. A presentation display shows the same camera preview, and the overlay says whether a TV has its own picture, a copy of the phone, or no separate picture. The phone picture does not shrink for the controls. Help and About are separate screens. AirPlay and HDMI session audio stay deferred.  
**Updated:** 2026-11-19 (second pass, after David's answers) — one continuous encoder and muxer per take, writing a fragmented MP4 in place into a Gallery entry that is visible from Start. Pauses and lens switches stay inside the file as black frames and real silence. A new numbered file starts only at a size limit (or a split setting). Up to 10 s may be lost on a crash or kill, and there is no repair step. A take sync file and an OpenTimelineIO timeline go to Documents. Camera denied: Allow camera or Open settings, plus Exit. Storage denied on API 23-28: warn and Continue, with Record and Stop greyed out. An orange dot sits at the top-left of the live view. An orientation pulldown replaces the landscape lock. Shipped translations replace "English only".  
**Updated:** 2026-11-19 (third pass) — a change of picture shape or resolution starts a new part with no black bars. Audio runs continuously across parts and the parts butt together with no timeline gap. The `.otio` timeline in Documents is the only sidecar; the separate sync JSON is gone. Parts are `-01`, `-02`. The orientation pulldown has the proposed list, default Landscape (either way), and "locked while live" means while recording or outputting.  
**Updated:** 2026-11-19 (fourth pass) — the pause is continuous blank and silence by default. If the encoder pads blank frames past a budget, the take ends the part at the pause and starts a new one at resume. A QuickTime timecode track in every part is in the main plan. There is no FCPXML export. The screen is black while the camera reopens. The `.otio` carries resolved settings and the encoder name, not the phone model or Android version. New settings: video and audio bitrate, and opt-in GPS location in the movie metadata. A small sync WAV (the recorded audio around the chirp) is written next to the `.otio` and placed in the timeline at the sync point.  
**Updated:** 2026-11-19 (fifth pass) — the pause budget is accepted. The `.otio` uses only standard OpenTimelineIO fields, with no `camera_cast` metadata. The MP4s carry only standard tags: timecode, creation time, and opt-in location. The codec setting offers the phone's hardware video encoders, and the design leaves room for software encoders later. The sync WAV is a generated copy of the chirp, padded with 1 s of silence before and 3 s after. It is placed where the chirp actually is in the movie's own audio.  
**Updated:** 2026-11-19 (sixth pass) — a human-readable settings note goes in a standard OTIO Marker name, at take start and at each change of the requested bitrate, rate mode, encoder, or lens. Each MP4 part names the Android codec that encoded it in the standard encoding-tool tag (`©too`), never Camera Cast. There is no MP4 comment tag.  
**Updated:** 2026-11-19 (seventh pass, after the planner's review and David's answers):

- F1 and F11 now describe the screen on master.
- One take is one or more parts.
- CameraX is the preferred camera driver. Camera2 is a fallback only if an on-device probe shows CameraX can't deliver recording-size frames to the app's encoder.
- Requirements are stated as what, why, and acceptance, with implementation left to the planner and coder.
- The foreground service runs only while live. David confirmed this, superseding the earlier "service stays up during preview" decision.
- `.otio` media references are relative paths, and the copy layout is written down.
- One framing rule for the phone and the TV: anchored top-right, the largest picture that fits, no crop or centring (§6.5).
- No plain-MP4 copy: older editors are the user's concern.
- The timecode and `©too` muxer work comes after a recorder that already writes playable fragmented MP4.

**Updated:** 2026-12-02 — About has a Privacy policy item that opens the published policy (F30).  
**Updated:** 2026-12-21 — Settings can reach a Chromecast for local setup and show its state (F31).  
**Updated:** 2026-12-21 — Chromecast setup can rename the device, join a Wi-Fi network, and forget a saved network (F32).

**Product owner:** David Lang.

---

## 1. Purpose and product summary

Camera Cast is a native Android app. The display name is Camera Cast. The application id is `com.davidlang.cameracast`. This checkout, the `master` branch of camera-streaming, is the repository.

The app:

1. Shows an immersive camera preview. The picture follows the framing rule (§6.5): anchored top-right, the largest size that fits. The controls sit in the leftover band (left in landscape, below in portrait). When the band is too narrow, or full screen is on, the controls appear on top of the picture when asked for and auto-hide.
2. Records one take at a time, as one or more numbered parts (F4, F22, F24). The file is the camera, not a picture of the screen, so overlay controls and lens-limit circles are not in the movie.
3. Lets the person pause without dropping time from the file. The pause is blank and silent. The phone preview stays live unless the blank-screen setting is on and no presentation is showing.
4. Offers zoom, other rear lenses, and front or back camera from the overlay. The back main camera is the default.
5. Shows that same camera preview on a presentation display when Android provides one, and says honestly what a TV is showing when it does not.

User-visible sentences go through the translation catalog (`app/src/main/i18n`, the shared pipeline). The app ships English plus the committed locales. The bundled manual is English. Help is a list of tips. About shows the version and the licenses. Neither is the manual. They have no translate action.

The sync mark is part of recording. Cast, Miracast, and Presentation are part of the app. AirPlay and HDMI session audio stay deferred. Recording does not depend on a TV being connected.

---

## 2. Goals and non-goals

### 2.1 Goals

- Run on Android 6 (API 23) and target a current Play SDK (API 36).
- Immersive preview. The screen stays on during preview and recording.
- One take per start, saved as one or more Gallery-visible parts, `-01`, `-02`, …, written in place into their final location while recording. No temporary pieces, no join, no copy at Stop. A new part starts at a size limit or the split setting, at a camera change that alters the picture shape or resolution, at a pause on a phone whose encoder pads blank frames, or for any other reason continuing one file can't work. Some phones will never keep a pause inside one file. The `.otio` timeline lines the parts up. The next start creates a new take.
- A crash, kill, or dead battery leaves playable parts missing at most about 10 s, with no repair step. Recorded bytes are never deleted by the app.
- Pause keeps the timeline: the paused span is black and silent, audio and video stay in sync, and it costs little space (F4).
- Record audio on by default. If the microphone is denied, record video anyway and warn once. The finished movie still has an audio track that contains the sync mark.
- A recording plays one sync chirp and flashes the screen white after the file clock is running. It does not repeat on pause or resume. The volume-bump setting defaults to on.
- Default recording size is the highest size the active camera can record. A setting can lower that cap. The file is not scaled to a TV.
- An orientation pulldown replaces the landscape lock (modes in §6.7, default Landscape either way). The file orientation is fixed at Start and stays upright.
- Autofocus is not required. Tap-to-focus is best effort on cameras that can focus.
- A foreground service owns the session while live (recording, or outputting to another display). A trip to Settings, Cast settings, or another app never ends a take or an output. When nothing is live, leaving the app releases the camera at once, and the camera reopens on return (F28). On current Android the service uses the camera type, and the microphone type when this take records audio.
- Low storage finalizes before the disk fills. If the screen turns off and the camera is lost, finalize and notify. Battery warnings at 15% and 5% do not stop recording by themselves.
- The notification can pause, resume, and stop, and can open the app.
- When Android provides a presentation display, show the live camera there from the same picture, with no overlay, lens circles, sync flash, or orange dot. Both screens use the framing rule (§6.5). The controls fill the leftover band in one scrolling column (F11), or sit in one 104dp column on top of the picture when full screen is on. Opening the controls does not shrink the phone preview or the presentation.

### 2.2 Non-goals for the recording session

- AirPlay.
- HDMI session audio. The phone speaker remains the sync reference.
- Photo capture, filters, editing, cloud backup, or a second simultaneous camera.

---

## 3. Requirements

| ID | Requirement |
| --- | --- |
| F1 | Launch shows the preview immersive, with the system bars hidden. With full screen off and a leftover band at least one 104dp column wide (landscape) or tall (portrait), the controls are shown in that band from launch and stay. Otherwise the controls start hidden: two taps or Volume Down long-press show them, and they auto-hide (F11). |
| F2 | The screen stays on during preview and recording. |
| F3 | Start writes the take straight into its final, Gallery-visible location while recording (MediaStore on API 29+; the public Movies folder on API 23-28). There are no temporary copies, no join, and no copy at Stop, so a take never needs more free space than its own size plus a small margin. **Acceptance:** a crash, kill, or power loss leaves every part playable, missing at most about 10 s of the end. There is no repair step. The next launch only makes sure an interrupted part shows its real length and says the last recording was interrupted. The app never deletes recorded bytes. |
| F4 | Pause keeps the take's clock running. By default the paused span is black picture and silence, with audio and video staying in sync, and it costs little space. **Acceptance:** a pause costs no more than about 1 s of live video per minute of pause. If a phone's encoder can't meet that (it pads blank frames), the take instead ends the part at the pause and starts a new part at Resume. Sync loss is at most about one frame, and the `.otio` records the gap. The app remembers which phones and encoders do this, so later takes split straight away, and re-checks after a system or app update. Resume does not chirp. |
| F5 | The file is blank and silent during every pause. The blank-screen setting defaults off. Off, the phone and a presentation both stay live. On, a presentation goes blank and the phone stays live. On, with no presentation, the phone goes blank. |
| F6 | Record audio is on by default. With no explicit choice, the movie's one audio track is the built-in microphone, or the open USB camera's own audio when that camera is selected and its audio opened. An explicit choice overrides that. The choice lists every input the system reports, plus that USB camera's audio when the camera is open. If the chosen source cannot be opened, the movie uses the built-in microphone and the status says so. A denied microphone still records video and warns once. The finished movie has one audio track: the chosen microphone when it was recorded, or silence with the digital chirp when it was not. The chirp is not mixed into a USB or other non-built-in movie track. Multi-mic is off by default and is separate from advanced cameras. On, each chosen source other than the movie source is its own 48 kHz mono 16-bit WAV, named with the take, and is not a track inside the movie. |
| F7 | Quality defaults to the highest size the active camera can record. A setting can lower that cap. The file is not scaled to a TV. |
| F8 | The back main camera is the default. The overlay and Settings can select the front camera. Zoom includes the other rear lenses. Advanced cameras is off by default. Off, the overlay button says Front or Back, and one row lists the other rear lenses when more than one back camera is reported. On, that same button is the only camera control. A tap cycles the cameras or opens a list, from a setting that defaults to a list. No row of camera buttons is added, and the lens row is hidden. A setting, on by default, treats every rear lens as one camera: the list is that rear camera plus the front camera, and zoom and the three-finger switch still move across the rear lenses, so the lens-limit circles can show. Off, the list names each rear lens that can be opened on its own, by facing plus wide, main, or long, or by focal length when the camera reports one. A physical lens is included only when it can be opened on its own and is not already listed. Zoom and the three-finger switch then stay on the picked lens, and the circles do not show. With advanced cameras on, a USB video camera that the phone does not already list is added to both of those lists, under its product name, or USB camera when that name is empty. Plugging it in adds it without a restart. Unplugging it removes it. A USB device that is not a video camera is not listed. The permission prompt appears only when that camera is picked. A refusal leaves it listed, and the next pick asks again. Advanced cameras off does not open a USB camera. That camera uses its own zoom range. Rear lenses as one camera still has a single rear entry, and zoom still moves across those lenses while that entry is selected. |
| F9 | Digital zoom on the current lens works while recording. A facing or lens change while recording is allowed only from the switch gesture and the overlay control. The picture is black while the camera reopens, and the audio keeps running. If the new camera has the same picture shape and size, the take continues in the same file. Otherwise it continues in the next part at the new camera's own size, with no black bars and no gap in the take's timeline (F24). The orientation is fixed at Start. That new part's frame rate is the new camera's rate. The settings note names the camera. A switch onto or off a USB camera follows the same rule: the picture is black while the camera reopens, the audio keeps running, a new part starts when the size or shape changes, and that part uses the new camera's frame rate. |
| F10 | At a lens limit, or when another lens would be optically better in the pinch direction, a small circle appears at the left edge for a wider lens and at the right edge for a longer lens. It fades after a few seconds and returns on the next pinch at that limit. It is not a button. It is not drawn into the movie. |
| F11 | The overlay is one vertical, scrolling column with these rows, top to bottom:<br>- two status lines (the phase, then the output sentence);<br>- Record (start, then pause/resume) and Stop, side by side;<br>- a horizontal zoom bar;<br>- the zoom buttons `--`, `-`, `+`, `++`;<br>- Facing and **Cast** (opens the system Cast or wireless-display settings). With advanced cameras on, Facing is the only camera control: it cycles or opens the camera list, and no row of camera buttons is added;<br>- one row per available lens when advanced cameras is off and more than one back camera is reported. Advanced cameras hides that row;<br>- Help and About;<br>- Settings;<br>- Exit.<br><br>**Full screen off:** the picture follows the framing rule (§6.5). It is anchored top-right at the largest size that fits, which on a phone means full height and right-aligned in landscape, and full width at the top in portrait. The overlay fills the leftover band: to the left in landscape (full screen height), below in portrait. If that band is narrower than 104dp, the picture does not shrink and the controls start hidden. If the leftover falls on both sides, as on a tablet or foldable, the overlay uses the larger one.<br>**Full screen on:** the picture fills the screen, and the overlay is one 104dp column on top of it (left side in landscape, the lower 3/5 in portrait).<br><br>When the band is at least 104dp and full screen is off, the overlay stays. Otherwise it auto-hides after the number of seconds in Settings (default 5) unless automatic hide is off. The orange dot (F21) is drawn at the top-left of the live picture. Exit, and Back when it would close the app, ask whether to stop a remote live-video cast. Stop casting starts focused, and the confirm key activates the focused choice. Keep casting leaves the route up. If the stop leaves the route up, the person acknowledges that the cast is continuing, then an open movie is saved and the app leaves with the route still up. Back or a tap outside the question stays in the app and does not save or change the route. That acknowledgement cannot be dismissed that way. A cable display does not ask. Back during recording, pause, or finalizing moves the task back and does not ask. Home, the power button, and swiping the task away do not ask. A phone-wide mirror then shows the rest of the phone. The app does not detect a mirror of one app and does not open Cast settings. |
| F12 | Volume Up double-press starts from preview, and pauses or resumes while recording. Volume Up long-press stops and finalizes, and does not start a recording. Volume Up short-press zooms in. Volume Down short-press zooms out. Volume Down long-press toggles the overlay. Volume Down double-press does nothing. |
| F13 | One finger, one tap focuses after the double-tap window, about 300 ms. One finger, two taps shows or hides the overlay and does not focus. Two fingers zoom only. A second finger cancels a pending tap. Two fingers that do not spread do nothing. Three-finger double-tap, with little movement, switches toward the better lens in the last pinch direction when rear lenses are one camera. When each lens is listed, that gesture stays on the picked lens. |
| F14 | An orientation pulldown replaces the landscape lock: Landscape (either way, default), Landscape (locked while live), Portrait (either way), Portrait (locked while live), Any (follow sensor), Any (locked while live), Match the external display. "Live" means recording or outputting to another display (the orange-dot condition), because streaming without recording is common. The file orientation is fixed at Start, and the movie stays upright through later rotations, including a 180° flip. Rotation never ends the take. The portrait layout must work, because Android 16 ignores orientation locks on screens 600dp or wider. |
| F15 | Camera permission is required. Without it the app never starts the camera session or a camera foreground service, from any screen, Settings and Exit included, and never crashes. It shows a full-screen explanation with Allow camera (Open settings when Android won't ask again) and Exit; Back exits. A disabled, missing, or busy camera, or a camera system that fails to start, gets the same screen. Microphone denied: record without it and warn once. Storage write denied (API 23-28 only): warn at startup with Continue; preview and output work, and Record and Stop are greyed out. Notifications denied (API 33+): say once that the notification's Pause/Resume/Stop actions are unavailable. `android.hardware.camera` is required; autofocus is not. When a remote live-video route is selected, that Exit and that Back ask whether to stop the cast. Stop casting starts focused. Keep leaves the route up. If the stop leaves the route up, the person acknowledges that the cast is continuing, then an open movie is saved and the app leaves. A cable display does not ask. A phone-wide mirror then shows the rest of the phone. |
| F16 | The first launch after a new install opens the manual, with an obvious exit. The first time the camera screen is shown, one short popup explains the double-tap, Start, Stop, Exit, and Help, and does not show again. Help is a tip list and can open the manual. About shows the app name, the version, the licenses, and the manual. They have no translate action. |
| F17 | If the screen turns off and the camera is lost, finalize and notify. Low storage stops the take cleanly before the disk fills, with about 50 MB plus 10 s of recording to spare. Battery warnings at 15% and 5% do not stop recording by themselves. Thermal warnings work the same way as battery warnings, and severe heat lowers the preview and presentation rate, not the recording. |
| F18 | One camera stream. One renderer draws it to the phone, the encoder, and, when Android provides a presentation display, that display (framing rule, §6.5), with no overlay, lens circles, or white sync flash. The phone keeps the live image. The phone picture does not shrink when the controls open. Removing the display closes the presentation and does not stop or pause the recording. If the copy cannot be shown, the presentation is closed and the status does not claim a separate picture. A USB camera opened from the advanced list is that same stream: it is previewed, presented, and recorded through the one renderer. The chirp file is unchanged, and the chirp is not mixed into the USB audio track. A USB camera is thermal when its YUYV modes include one whose height is twice another mode of the same width. The tall mode is opened, and the width and height are that mode's own. The phone, the recording, and the presentation show a colourised temperature picture: one iron palette, a bar down the side labelled with that frame's minimum and maximum, and a crosshair that starts at the centre. A single tap after the double-tap window moves the crosshair. A thermal camera does not focus. The controls, the lens circles, and the orange dot stay out of the file and off the presentation. A setting, off by default, also stores that stretch's temperature plane as an uncompressed 16-bit greyscale file, one little-endian sample per pixel, named with the take. The timeline references it for that stretch. Leading frames whose picture half is blank are discarded. On the camera 0bda:5840 the first 3.3 s are discarded. Before its audio interface is claimed, a kernel driver bound to that interface is released, and a driver this open released is attached again when audio stops, when the open fails partway, or when the device is unplugged. The USB path logs under CameraCastUsb: open and close, the mode read, audio detach and claim, stream start and stop, a failed audio step, the first raw frame, the first decoded frame, a decode-failure count, and each timeout, reopen, and fallback with its reason. A healthy stream logs no per-frame line. The stall and start checks count a decoded frame. A raw frame that does not decode does not count. A thermal frame that decoded and was held back still counts. On a thermal camera the 4 s start window begins when the warm-up hold-back ends. On any other USB camera it begins at stream start. Decoded frames stopping for 2 s are a stall. While the device is still connected, a failed start or a stall reopens that camera twice, and a try that produces a decoded frame stays on it. When both tries fail, or the device is gone, the app returns to the default back camera and keeps a running recording. If the device is still connected, the status says the camera is connected and the picture stopped. The removed wording is used only when the device is gone. During a recording, that reopen is a black span and the audio keeps going. It does not start a new part when the size and shape stay the same. A fallback whose size or shape changes follows F9. |
| F19 | The overlay says which of the four output cases is true: this phone's screen is the picture; the other screen shows the camera; the TV is a copy of this phone; this cable is not showing a separate camera picture. A control opens the system wireless-display or Cast settings through the platform MediaRouter or a settings intent. It does not use the Google Cast SDK. If that intent does not resolve, the status stays on the phone-screen sentence. |
| F20 | A preview-cap setting defaults off. On, and only while a presentation is showing, the preview size follows that display's current mode. The recorded file still uses the recording-size setting. The chirp stays on the phone speaker and is not routed to the external display. |

| F21 | An orange dot at the top-left corner of the live picture (Android's own camera indicator is at the top right, and apps can't draw beside it). One style for every state. It is lit while recording (including paused) and while outputting to another display: a presentation, a cable mirror, or a Cast or Miracast route connected and mirroring. It is never in the file and never on a presentation. A mirrored TV shows it as part of the phone screen, and David accepted that. |
| F22 | Parts. Every file of a take carries a two-digit part number, the first included: `<base>-<yyyyMMdd-HHmmss>-01.mp4`, then `-02`, and so on (three digits past 99). A new part starts at a size limit (3.9 GiB on FAT volumes, any container limit, or the "Split every N GB" setting), at a shape or resolution change (F24), at a pause on a phone that pads (F4), or whenever continuing one file can't work. At a size limit the take continues with no lost frames or audio. Each part's place in the take is in the `.otio`. |
| F23 | Settings has a file base name, default `CameraCast`. The file is `<base>-<yyyyMMdd-HHmmss>-<part>.mp4`; the timestamp is always added. Spaces are allowed. `/ \ : * ? " < > |` and control characters are replaced, leading dots are removed, the name is capped at 60 characters, an empty field means the default, and a live example is shown. A change applies to the next take. |
| F24 | When the picture's shape or resolution changes mid-take, the take continues in a new part at the new size, with no black bars. The audio never stops, so the parts butt together in the take's timeline with no gap and the sync stays exact. A same-shape switch stays in one file. The phone preview and a presentation re-fit to the new shape by the framing rule (§6.5). |
| F25 | Encoding settings, applied to the next take or part. **Video codec:** every hardware video encoder the phone has for a codec that MP4 and current editors handle (H.264, HEVC, AV1), offered only where it works at the camera's size and frame rate. The default is H.264, the most widely editable; HEVC and AV1 carry an editor-compatibility note. Software encoders may be added later behind the same setting. **Video bitrate,** per codec and resolution: Auto (the phone's own default, as today), a few multiples of Auto, or a custom Mbps value, always within the range the encoder supports. **Rate control:** the modes the encoder supports; choosing constant bitrate warns that pauses may be split. **Audio bitrate:** Auto or 64-256 kbps. Settings shows the encoder, its range, the Auto value, an estimated MB per minute, and whether this phone splits pauses. |
| F26 | **Location in video (GPS)**, off by default. Turning it on asks for location while the app is in use; if refused, the setting turns off again. Approximate location is accepted. Location is read only while the app is open, never in the background. A fix up to about 2 minutes old at Start is written into every part as the standard MP4 location; with no fix, nothing is written. Location is never written to the `.otio`. The setting says the location travels with the file when it is shared. Before release, read the current Play Data safety form and decide the answer: location written into a file may count even though the app never transmits it. |
| F27 | Robustness. A camera or encoder problem mid-take does not end the take unless it is fatal (camera disabled, a fatal camera error, Do Not Disturb camera block, or a recoverable error lasting more than about 10 s). Otherwise the take continues in a new part when the camera or encoder recovers, and the `.otio` marks the lost span. A camera that fails to bind is reported, and Start is refused. Pause, Resume, and Stop are honoured in every phase; no tap is silently ignored. |
| F28 | Foreground service (David confirmed 19 Nov; this supersedes the earlier decision that the service stays up through preview). The app runs a foreground service and keeps the camera open in the background only while live: recording (including paused), or outputting to another display, including a Cast or Miracast route that is connected and mirroring. While live, nothing the person opens (the app's own screens, system Cast settings, another app, the power button) ends the take or the output. When not live, leaving the app (Home, power, another app, or system Cast settings) releases the camera and stops the service at once, with no grace period, and the camera reopens on return. The app's own Settings, manual, and licenses screens are part of the app and do not release it. The camera and microphone service types are used only when those permissions are granted. On the way out, a remote live-video route asks whether to stop that cast. Keep leaves the route up. If a stop leaves the route up, the person acknowledges that the cast is continuing, then the app leaves. A phone-wide mirror keeps showing the rest of the phone. The app does not detect a mirror of one app and does not open Cast settings. |
| F29 | Small behaviours. The presentation follows the framing rule (§6.5): no crop, no centring. The chirp volume bump applies only when the media output is the built-in speaker; otherwise it is skipped and the person is told once. A take's Gallery entries sort by when recording started. Status messages are one-shot: the notification shows the current phase plus any current warning. |
| F30 | **Privacy policy in About** (David, 2 Dec 2026; every one of his apps gets the same item). About has a Privacy policy item, not a top-level overlay or settings button, that opens the canonical published policy at `https://camera-cast.lang.hm/privacy/` in the browser. Why: the Play privacy policy must be reachable in the app. The label is a translatable string and ships in every committed locale. **Acceptance:** the item is visible in About; tapping it opens that URL in the browser; if no browser is available, the app does not crash (it tells the person and stays on About). Help may link to the same URL where it already talks about privacy. |
| F31 | **Chromecast setup reach** (David, 20–21 Dec 2026). Settings opens Chromecast setup, separate from the Cast button that only picks a route. The app joins the Chromecast open setup hotspot itself. A recreated setup screen, including on rotation, keeps that hotspot join. If the needed permission is denied, or that Android version cannot join from the app, the screen gives the Wi-Fi settings steps and continues when the phone is on that hotspot. Setup traffic is bound to that Wi-Fi and the bind is released when setup ends, is cancelled, or fails. The Chromecast address is the gateway of the joined link, or 192.168.255.249 when that link shows no gateway. The previous network's address is not used. The same screen finds Chromecasts already on the phone's network by the Cast advertisement, without using the internet, and a typed address reaches one when discovery does not. One client tries HTTPS on port 8443 first and uses HTTP on port 8008 only when 8443 is unreachable or those setup endpoints return 403. The choice follows the answer, not the model name. The Chromecast certificate is trusted only on that setup connection. Cleartext is a socket to that one host after 8443 failed, not an app-wide cleartext permission. The screen shows the name, model, and firmware from eureka_info, the networks from the Chromecast scan with signal and whether each is secured, and configured_networks when the device returns any. INTERNET is declared for the sideload flavor and the Play flavor, for that local setup plus Play Billing for the optional tip. Wi-Fi permissions cover the join and the scan. A Wi-Fi scan uses the fine location permission the app already has, including on API 33 and later, because startScan and getScanResults still require it, and that scan does not set gpsInVideo. Help and the manual say setup is in Settings and to stay on the hotspot when Android warns that it has no internet. **Device checks:** on the 2013 1st gen and on the Ultra, join the setup hotspot from the phone and see the name, model, firmware, scanned networks, and saved networks; with mobile data on, setup still reaches 192.168.255.249; a Chromecast already on the phone's network is found, and a typed address reaches one when discovery does not. |
| F32 | **Chromecast setup Wi-Fi and name** (David, 20–21 Dec 2026). From the Chromecast setup screen the person can rename the device, give it a Wi-Fi network, and forget a saved network. A secured network asks for its password, including a network that is already saved. The password is encrypted to the public_key in eureka_info with RSA PKCS#1 v1.5 and sent only as enc_passwd to that Chromecast. It is not stored, logged, or shown after entry. An open network sends no password. connect_wifi uses the wpa_auth and wpa_cipher from that SSID in the device scan. A secured request is never built without enc_passwd. A password-free connect_wifi is not sent. On the setup-hotspot path the app waits until eureka_info reports connected on the target SSID, then sends save_wifi. A wrong password, a missing network, or a timeout is a failure and nothing is saved. On the LAN path, no reply from the old address is not the result. When the phone can reach the Chromecast on the new network, the app confirms there and sends save_wifi there. Otherwise it watches for that device's setup SSID for a bounded time. Success is reported only when the join is confirmed, or when the device does not reappear on that SSID and the person confirms it works. When the device reappears on its setup SSID, the app says it could not join and names that SSID, then offers the hotspot path. It calls forget_wifi for the target only when this attempt failed and that SSID was absent from the saved list read before the attempt, then reads the list again. A network that was already saved, and a successful join, are not forgotten. If the list cannot be read, the app does not report success. When the person changes the name, a hotspot rename that drops Wi-Fi is not a failure. The app sends the name after a successful Wi-Fi save when it can then reach the device. Otherwise it rejoins the renamed hotspot and continues. An unchanged name is not sent. Forgetting a saved network asks first, names that network, and says when it is the one in use that the Chromecast may open its setup hotspot. The request is forget_wifi with that entry's wpa_id. The screen then shows the list it reads back. If the device stops answering, the screen says what happened and offers the hotspot path. When remoteLiveRoute is true and the selected route is the Chromecast being set up, the screen warns that changing its Wi-Fi drops the cast. It does not refuse. Help and the manual describe rename, joining a network, staying on the no-internet hotspot, the reconnect after a rename, and forgetting a saved network. **Device checks:** on the 2013 1st gen and on the Ultra, rename, join a network with its password, and forget a saved network from the phone; a wrong password is a failure; a failed LAN join that returns on the setup SSID is reported and a newly added network is not left saved. |

Gestures in F12 and F13 are the current choice, not a frozen contract. A later plan may change them. Until then, Volume Down double-press does nothing: it is not a mid-class chirp.

---

## 4. Platform baseline

| Setting | Value |
| --- | --- |
| Display name | Camera Cast |
| Application id | `com.davidlang.cameracast` |
| Repository | This checkout |
| Language | English plus the committed translation locales; manual in English |
| Minimum platform | API 23 |
| Target platform | API 36 |
| Camera | Required. Autofocus not required. |
| Recording owner | Foreground service. Camera type on current Android, plus microphone type when audio is on. |

---

## 5. Architecture

One session owner, a service, holds the camera and the file. It is in the foreground only while live (F28). The activity shows the preview, the overlay, and settings. While live, a trip to the app's Settings or manual, to system Cast settings, or to another app never ends the take or the output. When nothing is live, leaving the app for system Cast settings or another app releases the camera, which reopens on return. The app's own Settings, manual, and licenses screens do not release it.

One capture session feeds the preview and the recording while a take is active. Preview alone is bound when nothing is recording. A second preview use case is not bound. The phone shows that preview. A presentation display, when Android provides one, shows the same picture (framing rule, §6.5), without the overlay, the lens circles, or the sync flash. The saved movie is the camera buffer. Overlay controls, the lens-limit circles, a blanked screen, and the white sync flash are not drawn into the file. The torch, when it flashes with the mark, is the camera torch rather than a composited frame.

The recording path is the app's own, because CameraX's `Recorder` can't leave a playable file after a kill or continue into a second file without a gap. The camera's frames reach the app's own encoders, which write fragmented MP4 straight into the final location. One drawing path feeds the encoder, the phone preview, and a presentation. **Camera driver:** CameraX is the default and preferred driver. It must deliver recording-size frames (up to the camera's highest recording size) into the app's encoder path while also feeding the preview. Camera2 is used only as a fallback, and only if an explicitly invoked on-device probe on the Pixel and the Armor (devices David picks) shows CameraX can't do that on a tested device. No pipeline code is written before the probe. CameraX is a library built on Camera2; it is not a different camera system. Pause, lens switches, parts, and loss limits are as in F3, F4, F9, F22 and F24. The finished take always has one audio track per part. Extra microphones, when multi-mic is on, are separate WAV files, not more tracks in the part.

Session preferences and the first-run flag have one store. The activity, the service, and the manual reader read that store after each write. There is no second copy that can diverge.

The manual is bundled in English. The reader’s web-translate actions stay hidden. Help is a tip list. About shows the version, the licenses, and a Privacy policy item (F30). The manual reader is separate.

---

## 6. Decisions

### 6.1 Pause

Pause keeps the timeline. The picture in that span is blank and the audio, when the take has any, is silent. Resume does not chirp. The phone stays live during pause so the person can aim, unless the blank-screen setting is on and no presentation is showing. With a presentation showing, that setting blanks the TV and leaves the phone live. The setting defaults off. The file is blank during every pause either way.

### 6.2 Quality and camera

The default size is the highest the active camera can record. A setting lowers the cap. There is no separate ceiling such as 4K, and the file is not scaled to a TV. The back main camera is the default. Front is available from the overlay and from Settings. Other rear lenses are part of zoom. Digital zoom on the current lens continues while frames are being written. A non-seamless lens or facing change during those frames is refused, except the overlay control and the three-finger switch, which insert a short blank span (audio continues) and continue, in a new part if the shape or size changes.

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

With no explicit choice, that track is the built-in microphone, or the open USB camera's own audio when that camera is selected and its audio opened. An explicit choice overrides that. The choice lists every input the system reports, plus that USB camera's audio when the camera is open. If the chosen source cannot be opened, the movie uses the built-in microphone and the status says so. The choice is read when a take starts. A change applies to the next take.

Multi-mic is off by default and is separate from advanced cameras. On, each chosen source other than the movie source is its own 48 kHz mono 16-bit WAV in the same folder as the other sidecars, named `<base>-<stamp>-mic-01.wav` (then `-02`, …). Those files are not tracks inside the MP4. The timeline references each on its own audio track for the span it recorded. An extra source that cannot be opened is skipped and the status names it. The movie track still records. A source that disappears mid-take ends that WAV. The video continues. Pause writes silence into each extra WAV for the paused span. With record audio off, the movie track is silence plus the digital chirp, and multi-mic writes nothing.

After a recording starts, the phone plays one chirp on the music stream and turns the screen white for the first 80 ms. The torch, when the active camera has one, is on for that same 80 ms. Pause, resume, stop, a lens switch, and Volume Down double-press do not play the chirp.

The chirp is two identical 80 ms logarithmic sweeps from 2 kHz to 6 kHz at 48 kHz, with 200 ms of silence between them. If the volume-bump setting is on and the music volume is below 70 percent, the app raises it to 70 percent for the mark and restores the previous level afterward. The setting defaults to on. `SettingsStore` is the only writer. The activity writes it. The service reads it when a recording starts.

The sync point is where the first sweep starts in the movie's own audio. **Acceptance:** with the microphone on, it is found in the recorded audio to the sample, searching a window of at least 1 s around the expected time (wider if a device check shows the chirp starting late). With the microphone off, the chirp is inserted at a known point, so the position is exact. If detection fails, the position is estimated from the audio output's playback time, typically within about 20 ms, and the marker says "estimated". The chirp plays on the built-in speaker, never Bluetooth.

When the movie track is the built-in microphone, the chirp in the file is the one that microphone heard. The app does not mix a second digital copy into that track, nor into a USB or other non-built-in movie track. When the movie track is not the built-in microphone, the chirp stays in the sync WAV and the movie marker is estimated. When audio was not recorded, the track is silence for the whole file except the chirp PCM at `markOffsetMs`. `digitalMark` is true only in that case.

Two sidecars are written per take in `Documents/Camera Cast/` on API 29+ (beside the movies on API 23-28), with the same base name and timestamp as the movies. When raw temperatures are on, a thermal stretch also writes `<base>-<stamp>-temperatures.raw` (and `-02`, `-03`, … when the take has another thermal stretch) in that same folder: uncompressed 16-bit greyscale, one little-endian sample per pixel, no chroma and no codec. Pause writes no temperature frames for the blank span. Extra microphone WAVs, when multi-mic recorded them, are further sidecars in that same folder. There is no other sidecar.

**`<base>-<stamp>.otio`**, an OpenTimelineIO timeline using **only standard OTIO fields** (no app-specific metadata). Requirements:
- The parts are clips in take order, on a video and an audio track, at their true offsets in the take. Gaps stand for split pauses and lost spans. The timeline starts at the take's time of day.
- The clip ranges agree with each part's embedded timecode, so editors place them correctly.
- Media references are relative URLs from the `.otio` to the parts, mirroring the phone's folders (`../../Movies/Camera%20Cast/<file>`; the bare file name on API 23-28). The sync WAV is a clip on its own audio track. The temperature file, when there is one, is a clip on its own track and a relative URL beside the `.otio`. Each extra microphone WAV is a clip on its own audio track for the span it recorded, and a relative URL beside the `.otio`. It is not a movie part.
- Markers, as plain-language marker names (OTIO's standard marker name):
  - the sync point: "Sync chirp", "Sync chirp (digital, mic off)", or "Sync chirp (estimated)";
  - lost spans: "Lost 2.1 s (reason)";
  - **settings notes**, at take start and at each change of requested video bitrate, rate mode, encoder, or lens, in plain units with no versioning. Example: `Settings: video 17 Mbps requested (Auto), VBR, encoder c2.qti.avc.encoder (H.264), lens back wide 6.8 mm (24 mm equiv.); audio 128 kbps`.
  - Markers must be readable by older OTIO readers as well. Notes that fall on the same frame share one marker. The pause's internal bitrate drop is not a settings change.
- **Acceptance (free tools):** the `.otio` loads without errors in the OpenTimelineIO reference library. With `Movies/Camera Cast` and `Documents/Camera Cast` copied as siblings, every movie-part reference, resolved from the `.otio` file's folder, names an existing part. Clip offsets and durations of the movie parts agree with each part's timecode and length as ffprobe or mediainfo reports them. The temperature file is an extra reference for a thermal stretch. It is not a movie part, and ffprobe is not applied to it. An extra microphone WAV is the same kind of reference: not a movie part, and ffprobe is not applied to it. Movie parts remain the references whose timing ffprobe must match. Marker names carry the sync, lost-span and settings text. The app does not export FCPXML. Compatibility with specific commercial editors is not a requirement; problems there come in as user bug reports.
- **Copy layout for editing on a computer:** copy `Movies/Camera Cast` and `Documents/Camera Cast` together as siblings under one parent, as on the phone; the references then resolve. If they're copied flat into one folder, the editor relinks once by file name; the names are unique.

**`<base>-<stamp>-sync.wav`**, a generated file. It holds the exact chirp the app plays, with 1 s of silence before and 3 s after (about 0.4 MB), and no recorded sound. It is a standard Broadcast WAV carrying its time-of-day position, and it sits in the `.otio` exactly over the chirp in the movie's audio (see the sync point above). Editors line up other cameras and recorders against it by waveform without loading the movie.

Each MP4 carries only standard metadata:
- a timecode track (time of day at the part's first frame);
- its creation time;
- the opt-in location;
- the encoding-tool tag naming the Android codec that encoded it (never Camera Cast; a future bundled encoder names itself);
- the codec details in its own stream headers.

There is no custom tag, no comment tag, and no app version. **Acceptance (free tools):** ffprobe or mediainfo shows the timecode track starting at the part's first-frame time of day, and shows the encoder-delay edit list, so the audio and video start together. mediainfo or exiftool shows the encoding-tool tag. The sync WAV, placed at its `.otio` position, lines up with the chirp in the movie audio extracted with ffmpeg. The timecode track and the encoding-tool tag come after the recorder already writes playable fragmented MP4: they need muxer work beyond what Media3 offers today.

### 6.5 TV output

Cast, Miracast, and Presentation are part of the app. They are not a second recording path. A missing TV does not drop a recording. Connecting or removing a display does not stop or pause the movie. Overlay chrome is not drawn into the movie or onto the presentation.

The app uses the platform `MediaRouter`, not the Google Cast SDK. A presentation is shown only for a display Android marks as a presentation display. The image is the same camera picture as the phone.

**Framing rule (David, 19 Nov).** On the phone (full screen off) and on a presentation display, the picture keeps its aspect and is never cropped or centred. It is anchored to the top and right edges and scaled to the largest size that fits entirely before it reaches the bottom or left edge. Any leftover space is at the left, the bottom, or both. On a phone this gives the same result as "full height, right-aligned" in landscape and "full width at the top" in portrait. It is better on tablets, foldables, ultrawide or portrait monitors, and video walls. **Acceptance:** on a 16:9 TV, a 4:3 picture is full height against the right edge, with the empty strip on the left. A 16:9 picture on a 16:9 TV fills it exactly. On an ultrawide or portrait display, the same top-right anchoring holds. A mirrored display copies the phone screen, so it follows the phone's layout. This replaces today's fill-and-crop on the presentation. Full screen on is the person's choice to fill the phone screen, and it is unchanged (F11).

Opening the controls does not shrink the phone preview or the presentation. The controls are never on the presentation. A mirrored TV (Cast or Miracast without a presentation, or a cable mirror) shows the whole phone screen, including the controls and the orange dot; David accepted that. If the presentation cannot be shown, it is closed and the status does not claim a separate picture.

The overlay status is one of four sentences. No extra display: this phone's screen is the picture. A presentation is showing: the other screen shows the camera. A wireless-display route is selected and there is no presentation: the TV is a copy of this phone. An external display is not a presentation display, or the presentation failed: this cable is not showing a separate camera picture. The overlay control opens the system wireless-display or Cast settings. If that intent does not resolve, the status stays on the phone-screen sentence.

The blank-screen setting defaults off. During pause the file stays blank either way. With the setting on, a presentation goes blank and the phone stays live. With the setting on and no presentation, the phone goes blank, which is also what a copied TV shows.

A separate setting, default off, caps the preview size to the presentation display's current mode while a presentation is showing. It does not change the recorded file. Turning it on with no presentation display does nothing to the preview. The cap is not applied by rebinding during an open take, because that would drop the recording. It applies the next time the preview is bound.

When a leave is about to close the app and a remote live-video route is selected, the app asks whether to stop that cast. Stop casting starts focused. Keep leaves the route as it is, so a phone-wide mirror shows the rest of the phone after the app leaves. Stop moves the live-video selection to the local route and re-reads when the route changes or about a second has passed. If the route is no longer remote, the app leaves with no second dialog. If it is still remote, a dialog the person cannot dismiss with Back or a tap outside says the cast is continuing; acknowledging it saves an open movie and leaves the route up. The app does not open Cast settings and does not try to classify a cast it did not start. A cable display does not ask. The app does not detect a mirror of one app.

AirPlay stays deferred. It must stay capability-gated so the API 23 app does not load a newer sender, and a missing AirPlay path must not block recording.

HDMI session audio stays deferred. The phone speaker remains the acoustic reference for the sync mark. The chirp is pinned to the built-in speaker. Whether a wired display should also carry session audio is not decided here.

### 6.6 Language

Sentences are translated through the shared catalog and the committed locales ship. The manual ships in English. Help is a tip list. About shows the version, the licenses, and a Privacy policy item (F30). They are not the manual. They have no translate action.

### 6.7 Orientation and health

Orientation is the pulldown in F14.

The screen stays on while the preview or the recording is up. There is no separate wake lock. If the screen turns off and the camera is lost, the file is finalized and the person is notified. Low storage finalizes before the disk fills. Battery warnings at 15% and 5% do not stop the recording by themselves.

---

## 7. Testing strategy

JVM behavior checks run with `build_app --unit-test`.

Device checks belong to David: record, pause, and resume on a phone, and confirm the file duration includes the pause and the picture in that span is blank. Also confirm the preview stays live during pause unless the blank-screen setting is on and no presentation is showing, that Volume Up long-press does not start a recording, that a recording plays one chirp from the phone speaker and does not play another on pause or resume, and that a denied microphone still produces a file with an audio track and one warning. With a TV: a Cast mirror shows a copy and the overlay; a USB-C display either shows a separate camera picture or the cable sentence; unplugging does not stop the recording; the presentation has no overlay, lens circles, or white flash; opening the controls does not shrink the phone preview or the TV. On exit with a wireless mirror, try both answers, and a stop the app cannot complete: the person acknowledges that the cast is continuing, the route stays up, and the recording is saved. A cable display asks nothing. Every committed leave leaves the recording saved. A phone-wide mirror keeps showing the rest of the phone. With advanced cameras on, plug in a USB video camera, pick it, accept the permission prompt, and confirm the picture is previewed and recorded. Unplugging it while recording continues the take on the back camera and the status says the camera was removed. A thermal camera shows a colourised picture, including the bar and the crosshair, on the phone, in the recording, and on a presentation. A tap moves the crosshair and does not focus. With Save raw temperatures on, the stretch also has the greyscale temperature file and the timeline names it. With the setting off, only the colourised movie is written. Pause adds no temperature frames for the blank span. The capture stick is not a thermal camera. The chirp file is unchanged. With a USB camera, logcat tag CameraCastUsb shows the open, the audio detach and claim, the stream start, the first raw frame, and the first decoded frame, and a healthy stream adds no per-frame line. A camera whose frames do not decode, or whose decoded frames stop, is reopened twice and then the preview returns to the back camera. If it is still plugged in, the status says the camera is connected and the picture stopped. The removed wording appears only when it is unplugged. After that camera is left, or the app is closed, its audio is registered with Android again. A thermal camera's warm-up does not reopen it. A recording that is running stays up: the reopen is a black span with the audio continuing, and a fallback continues the take on the back camera.

---

## 8. Risks

| Risk | What to do |
| --- | --- |
| A pause API removes the gap from the file | The paused span stays in the take's timeline (F4). |
| The app is killed mid-take | Parts are written in place and stay playable. Up to about 10 s is lost, with no repair step (F3). |
| A pending MediaStore row expires after about 7 days on API 30+ | The row is visible from Start (decided), so nothing expires. |
| An editor does not read fragmented MP4 or multi-part takes | Decided (David, 19 Nov): there is no plain-MP4 copy or remux. An editor that can't handle the output is the user's concern. Commercial-editor compatibility is not a requirement. |
| A camera switch changes the encoder settings | Same shape and size: same file. Different shape or size: a new part, with the audio continuous (F24). |
| A lens switch drops samples with no gap | The reopen is a black span with the audio running, so the take's timeline has no gap (F9). |
| An encoder pads blank frames up to its bitrate | Split at pause on phones over the pause allowance, and remember which phones those are (F4). |
| Location in a shared file surprises someone | Off by default, explained in Settings, never in the `.otio`. |
| Two hardware encoders cannot coexist at 4K | The black span covers the switch, whatever the order the encoders need (F9). |
| The overlay or the lens circle is captured into the file | Record the camera, not the screen. |
| Storage fills mid-take | Finalize before the disk is full. |
| The screen turns off and the camera closes | Finalize and notify. |
| A display coming or going stops the recording | Do not stop or pause when a display is added or removed. Close the presentation and keep the take. |
| The status claims a TV picture the app is not showing | Say the phone, the copy, or the cable sentence instead. Close a presentation whose copy cannot be shown. |

---

## 9. Resolved and still open

Resolved for this product:

- Display name Camera Cast. Application id `com.davidlang.cameracast`. This checkout is the repo.
- Recording starts from the overlay or from Volume Up double-press. Launch shows the preview, with the controls in the band when there is room (F1).
- One take per start, as one or more parts (F4, F22, F24). Pause keeps the timeline as a blank silent span (or a split on padding phones). No chirp on resume. No mid-class chirp. One chirp after recording start, in an audio track even when the microphone is off. The screen flashes white with that chirp. The `.otio` marks the sync point. The volume-bump setting defaults to on.
- Quality defaults to the highest size the active camera can record, with a setting to lower it.
- Orientation pulldown replaces the landscape lock (modes and default decided in the third pass). Camera-denied screen with Allow camera or Open settings, plus Exit. Storage denied on API 23-28: warn, Continue, Record and Stop greyed. Gallery entry visible while recording. Up to 10 s lost on a crash is acceptable. Orange dot at the top-left of the live view, one style. Parts are always numbered from -01. Split every N GB setting. Base name with an always-added timestamp, spaces allowed. The `.otio` in Documents is the only sidecar besides the sync WAV (2026-11-19).
- Record in place, kill-safe fragmented MP4, no join or copy, never delete recorded bytes, rollover to numbered parts at a size limit (2026-11-19).
- Camera denied: explain and exit cleanly, never crash (2026-11-19).
- Orange in-app on-air dot, file base-name setting, `.otio` timeline (standard fields only) plus a generated sync WAV in Documents, standard-only MP4 metadata, hardware codec choice, `-01` part numbers, new part on shape or resolution change, orientation list with default Landscape either way, timecode track in every part, no FCPXML export, black during reopen, bitrate settings, GPS opt-in, padding fallback at pause (2026-11-19).
- Back camera is the default. Front camera comes from the overlay or Settings. Zoom includes other lenses. Autofocus is not required.
- The phone stays live during pause unless the blank-screen setting is on and no presentation is showing. With a presentation, that setting blanks the TV and leaves the phone live. The setting defaults off.
- Cast, Miracast, and Presentation. One preview is shared. The overlay tells the truth about the TV. The preview-cap setting defaults off.
- Translations ship through the shared catalog; the manual is English.
- About has a Privacy policy item that opens `https://camera-cast.lang.hm/privacy/` in the browser (F30, 2026-12-02).
- Gestures in §6.3 are the current choice, not frozen.

Nothing is pending David. Framing (§6.5) and the plain-MP4 question (no copy) were decided on 19 Nov. The Privacy policy item in About (F30) was decided on 2 Dec.

Pending a device: the camera-driver probe.

Pending a read of the current Play Data safety form: whether opt-in location written into the movie counts as collected data.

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
