# ENGINEERING_LOG


## 2026-08-21 - clone-orchestration-project execution start

- Approved plan: sandbox/plans/clone-orchestration-project-20260821-1819-plan.md
- Work: add ./clone-orchestration-project to clone this example into git_home/<name> with orchestration + master worktrees
- First action per STANDARD BLOCK; host has no ./build_app (phase gate: bash -n + forensic read)

## 2026-08-21 - clone-orchestration-project landed (staged)

- Added ./clone-orchestration-project (discovery, clone --no-hardlinks as primary, orchestration+master worktrees, fix-perms --skip-sudoers)
- README.md + project-facts.md document the helper
- Verified: bash -n; --dry-run SomeName from this tree, git_home, and --source (same source/dest)
- git commit blocked: ai-orchestrator has no user.name/email (changes remain staged)

## 2026-08-21 - clone-seed-worktree-config execution start

- Approved plan: sandbox/plans/clone-seed-worktree-config-20260821-1840-plan.md
- Work: seed dest+master project.config via ve_seed_worktree_project_config; dest-root DAC 2775; --repair; repair torque-ford-gas-tracking
- First action per STANDARD BLOCK; host has no ./build_app

## 2026-08-21 - clone-seed-worktree-config script landed; live --repair blocked

- clone-orchestration-project now seeds dest+master project.config via ve_seed_worktree_project_config, dest-root chown 2775, and --repair
- Live --repair of torque-ford-gas-tracking failed in this session: dest is 770 dlang:dlang and sudo is blocked (Landlock no-new-privileges)
- Human: run as dlang ./clone-orchestration-project --repair /home/dlang/git/torque-ford-gas-tracking

## 2026-08-21 - clone-landlock-exec-dac execution start

- Approved plan: sandbox/plans/clone-landlock-exec-dac-20260821-1901-plan.md
- Work: fix-perms lists agent-landlock+env; clone do_fix_perms uses this tree fix-perms with explicit DEST and DEST/master; force landlock 775
- First action per STANDARD BLOCK; host has no ./build_app

## 2026-08-21 - clone-landlock-exec-dac landed

- fix-perms: agent-landlock and env in executable-scripts list (2775/775 o+x)
- clone-orchestration-project: this-tree fix-perms --skip-sudoers DEST and DEST/master; force landlock 775
- Live dest not repaired from this session (sudo/Landlock nnp). Human: --repair torque-ford-gas-tracking as dlang

## 2026-11-12 - publish libpin kit 2026.10.24

- Vendored the libpin kit (fetch-deps, get-artifacts, VERSION, libpin-sandbox, libpin-bwrap, libpin-landlock) from libpin@1a98c91 (LIBPIN_VERSION 2026.10.24).
- rules.manifest now shares the full kit, not only fetch-deps, so deploy-orchestration can propagate it.
- Vendored fetch-deps keeps git_home=@@GIT_HOME@@ for manage-configs smudge (a leftover token is a hard error in this kit).
- .gitignore un-ignores third_party/VERSION so the kit stamp can be tracked.
- example pin: source_kind=seed-src, default=false, required artifact sha256.
- Kit tests: libpin/kit/tests/run.sh passed 134 / failed 0 at 1a98c91.

## 2026-11-18 - camera-cast recording session

- Started camera-cast-record: Camera Cast app, one MediaStore recording, pause kept as a blank silent span, design doc aligned to the agreed product.

## 2026-11-18 - camera cast sync mark

- Started camera-cast-sync-mark: one chirp and a white flash after recording start, a sidecar, a volume bump, and an audio track when the microphone is off.

## 2026-11-18 - camera cast TV outputs

- Approved plan: sandbox/plans/camera-cast-outputs-20261118-0730-plan.md
- Work: one CameraX preview drawn on the phone and on a presentation display, overlay status for the four TV cases, blank-screen and preview-cap behavior, manual and design doc
- Chirp stays on the phone speaker. Recording does not stop when a display comes or goes.

## 2026-11-18 - camera cast launcher icon

- Approved plan: sandbox/plans/camera-cast-launcher-icon-20261118-1849-plan.md
- Work: use the prepared mipmap set as the launcher icon; leave the notification icon and Play listing file alone

## 2026-11-18 - camera cast overlay and save failures

- Approved plan: sandbox/plans/camera-cast-overlay-and-failures-20261118-2018-plan.md
- Work: log save failures and keep the sentence on the status line, insert the movie only after the file exists, narrow overlay column with Exit and hide settings, and separate Help, About, and licenses screens with a rendered manual

## 2026-11-18 - camera cast overlay band

- Approved plan: sandbox/plans/camera-cast-overlay-band-20261118-2116-plan.md
- Work: size the overlay to the leftover band and flow the controls across as many 104dp columns as fit; full screen stays one column on the picture

## 2026-11-19 - preview is 16:9 unless Settings asks for 4:3

- Approved plan: sandbox/plans/camera-cast-preview-16x9-20261119-0014-plan.md
- Work: ask the preview for 16:9, or 4:3 when that setting is on, and follow the buffer on screen. The recorded size stays the quality setting.

## 2026-11-19 - camera cast overlay controls in the band

- Approved plan: sandbox/plans/camera-cast-overlay-controls-20261119-0049-plan.md
- Work: keep one column of controls in the leftover band, pinned visible unless full screen; record/pause and stop icons; zoom bar with -- - + ++; one facing button; Display opens the existing display settings

## 2026-11-19 - taller overlay buttons

- Approved plan: sandbox/plans/camera-cast-taller-buttons-20261119-0135-plan.md
- Work: put Front and Display on one row, Settings full width above Exit, text buttons 72dp, record and stop 60dp

## 2026-11-19 - shorter overlay buttons and finer zoom

- Approved plan: sandbox/plans/camera-cast-button-height-zoom-20261119-0208-plan.md
- Work: every overlay button 48dp; zoom buttons and volume zoom step linear zoom by 0.02 and 0.06

## 2026-11-19 - camera cast release shrinking

- Approved plan: sandbox/plans/camera-cast-release-shrink-20261119-0314-plan.md
- Work: minify and shrink the release build type, keep English resources only, and leave debug unshrunk. No keep rule.

## 2026-11-19 - camera cast translation setup

- Approved plan: sandbox/plans/camera-cast-i18n-setup-20261119-0424-plan.md
- Work: wire the Fuel Smoothing i18n generator and outstanding script, empty catalogs for the 106 LiveIMAP locales, and S() lookup from the application context. No sentences translated.

## 2026-11-19 - locale config needs resources.properties

- generateLocaleConfig failed without app/src/main/res/resources.properties (unqualifiedResLocale=en-US), the same file Fuel Smoothing and LiveIMAP ship.

## 2026-11-19 - overlay display button says Cast

- The overlay button, its help tip, and the manual sentence now say Cast. The button still opens the system Cast and wireless-display settings. Catalog files were not edited.

## 2026-11-19 - camera cast session lifetime

- Approved plan: sandbox/plans/camera-cast-session-lifetime-20261119-2145-plan.md
- Work: no camera foreground service without the camera permission, a full-screen explanation when the camera cannot be used, a storage warning on API 23–28 that greys Record and Stop, and release the camera as soon as the app leaves unless a take or another display is live.

## 2026-11-20 - camera unavailable reason

- Approved plan: sandbox/plans/camera-cast-camera-unavailable-20261120-0034-plan.md
- Work: the camera gate names why the camera is unavailable, and Allow camera or Open settings only for permission. A wireless cast or cable mirror no longer keeps the camera after the app leaves; a take or a showing presentation still does.

## 2026-11-20 - camera cast pending work

- Approved plan: sandbox/plans/camera-cast-pending-20261120-0148-plan.md
- Work: preview is the recorded frame, top-right and uncropped; orange dot on the phone picture; LFS-safe translation check; DESIGN.md sentences; manual translations; play-bundle.aab symlink. Recorder waits on a CameraX probe David runs.

## 2026-11-20 - camera cast recorder and Camera2 fallback

- Approved plan: sandbox/plans/camera-cast-recorder-20261120-0551-plan.md
- Work: in-place fragmented MP4 at the recording size, Camera2 when that camera and size miss, OTIO and sync WAV, timecode and encoding-tool tag, and the file, split, codec, GPS, and orientation settings. No device and no Play data-safety form.

## 2026-11-20 - recorder sync start and pause timeline

- Approved plan: sandbox/plans/camera-cast-recorder-fix-20261120-0813-plan.md
- Work: each part's first written video sample is a sync frame after the black kick is dropped, and a stop during an in-file pause keeps that stretched span in the part duration the .otio uses.

## 2026-11-20 - Camera Cast zoom, take length, and overlay

- Remember the front zoom and the back zoom, and restore each one on reopen without writing 1 first.
- Cap the microphone queue in every state, stop audio when the video stops, and correct creation time, timecode span, front rotation, and the encoder name.
- Overlay status is the word camera or mirror, so Exit stays on a 1280x720 landscape screen.

## 2026-11-21 - Camera Cast picture, zoom, and file time

- Fit the picture to the full screen first, pin the overlay only when leftover sides are still a column, and reserve the next rectangle before the old picture leaves.
- Zoom buttons move the camera: sixths for ++/--, one crop pixel for +/-. Drop the pinned CameraX zoom request.
- Write version 1 movie times and set MediaStore duration when a part is published. Update F19 and the English manual.

## 2026-11-24 - Camera Cast Material 3 styling update

- Approved plan: sandbox/plans/camera-cast-material3-styling-20261123-1000-plan.md
- Work: Material 3 Android Views, dynamic color and DayNight theming on secondary screens while keeping the camera preview and overlay dark, modernized camera overlay/gate/dialogs, Settings/Help/About/Manual/Licenses screens with MaterialToolbar, edge-to-edge, and predictive back.

## 2026-12-11 - Start camera-cast-test-cleanup-20261210-2106-plan (dispatcher job 20261211-120058-IMPLEMENT)

## 2026-12-11 - Start camera-cast-test-cleanup-20261210-2106-plan (dispatcher job 20261211-163206-IMPLEMENT)

## 2026-12-16 - Start camera-cast-exit-stop-cast-20261216-0424-plan (dispatcher job 20261216-043602-IMPLEMENT)

## 2026-12-16 - Start camera-cast-exit-stop-cast-20261216-0424-plan (dispatcher job 20261216-054715-FIX)

## 2026-12-16 - Start camera-cast-builtin-picker-20261216-0536-plan (dispatcher job 20261216-063611-IMPLEMENT)

## 2026-12-16 - Start camera-cast-builtin-picker-20261216-0536-plan (dispatcher job 20261216-071003-FIX)

## 2026-12-16 - Start camera-cast-external-usb-20261216-0537-plan (dispatcher job 20261216-074109-IMPLEMENT)

## 2026-12-16 - Start camera-cast-external-usb-20261216-0537-plan (dispatcher job 20261216-081928-FIX)

## 2026-12-16 - Start camera-cast-usb-review-fixes-20261216-1236-plan (dispatcher job 20261216-124404-IMPLEMENT)

## 2026-12-16 - Start camera-cast-usb-review-fixes-20261216-1236-plan (dispatcher job 20261216-130513-FIX)

## 2026-12-16 - Start camera-cast-thermal-overlay-20261216-0538-plan (dispatcher job 20261216-132817-IMPLEMENT)

## 2026-12-16 - Start camera-cast-thermal-overlay-20261216-0538-plan (dispatcher job 20261216-140302-FIX)

## 2026-12-16 - Start camera-cast-test-gaps-and-speed-20261210-2112-plan (dispatcher job 20261216-142439-IMPLEMENT)

## 2026-12-16 - Unit-test timings for orientation and framing checks

- Before any Gradle speed edit, `./build_app --unit-test` took 29.59s cold (`app/build` removed first; 68 tests) and 8.93s warm (the next run, up to date). `org.gradle.daemon` stayed false.
- With `org.gradle.configuration-cache=true`, the same pair took 30.16s cold and 8.81s warm. The edit is not kept: cold was longer, and the warm tenth of a second is not a shorter run. `./build_app` passes `--no-configuration-cache`, so that property does not change the timed command. It is false again.
- `generateI18nStrings` stays on the unit-test graph. Main code calls `S()`, so the unit-test compile needs that generated source.

## 2026-12-16 - Start camera-cast-mic-sources-20261216-2153-plan (dispatcher job 20261216-221826-IMPLEMENT)

## 2026-12-16 - Choose the movie microphone and record extra mics

- The movie still has one audio track. With no explicit choice it is the built-in microphone, or the open USB camera's audio. An explicit choice overrides that, and a source that cannot be opened falls back to the built-in microphone.
- Multi-mic stays off by default. On, each other chosen source is its own 48 kHz mono 16-bit WAV named with the take, referenced on its own timeline audio track, with silence written for a pause.

## 2026-12-21 - USB audio driver release and decoded-frame recovery

- USB audio now releases a kernel driver on that interface before claiming it, and attaches the driver again when audio stops, the open fails, or the device is unplugged. A failed detach skips the claim and keeps today's microphone fallback.
- The USB path logs under CameraCastUsb: open and close, modes, audio detach and claim, stream start and stop, the first raw frame, the first decoded frame, a decode-failure count, and each timeout, reopen, and fallback.
- A stall is decoded frames stopping. A raw frame that does not decode does not count, and a thermal frame held back still does. The thermal start window begins when the warm-up hold-back ends. Two reopens of a still-connected camera come before the back camera. The removed status is only for an unplug; a camera that is still connected says the picture stopped. A same-size reopen during a recording stays in the same part.

## 2026-12-21 - USB stall watch stops with the stream

- Stopping a USB take before it is live, failing to open, or detaching the preview drops the stall watch after the stream stops, so a stopped camera is not reopened and then sent to the back camera.
- A reopen checks the fan before it opens the camera. With no fan it closes, so the audio driver is attached again, and the log does not call that a failed open.
- The pump is joined until its current decode finishes. A decode from a stream that has already stopped cannot write the decoded-frame clock, end the black cover, or reset the two reopen tries.

## 2026-12-21 - Chromecast setup reach from Settings

- Settings opens Chromecast setup. The app can join the open setup hotspot, or follow the Wi-Fi settings steps when it cannot, and it binds setup traffic to that Wi-Fi until setup ends, is cancelled, or fails.
- The same screen finds Chromecasts on the phone's current network by the Cast advertisement, and a typed address reaches one when discovery does not. The screen shows name, model, firmware, scanned networks, and saved networks.
- One client tries HTTPS 8443 first and uses an HTTP 8008 socket to that Chromecast only when 8443 is unreachable or the setup endpoints return 403. The Chromecast certificate is accepted only on that setup connection.
- INTERNET is declared for sideload and Play builds, with the Wi-Fi permissions the join and scan need. Help, the manual, DESIGN F31, and docs/privacy-draft.md describe the Settings entry, staying on the no-internet hotspot, and the permission text.

## 2026-12-21 - Chromecast setup scan, discovery, and HTTPS fallback

- Setup now asks for fine location on every Android version, and for nearby Wi-Fi devices on API 33 and later, because startScan and getScanResults still need fine location. A coarse-only grant no longer counts as enough to scan.
- The hotspot scan waits for scan results before listing SSIDs, so the first join attempt can see the Chromecast setup network.
- LAN discovery resolves one Cast advertisement at a time and continues after a failed resolve, so a second Chromecast is not dropped while another resolve is active.
- After HTTPS 8443 has answered the setup endpoints, a later HTTPS error stays on 8443. HTTP 8008 is still used when 8443 is unreachable or those endpoints return 403.

## 2026-12-21 - Chromecast setup keeps the LAN list, hotspot address, and join

- A hotspot Wi-Fi scan updates the setup screen only while that join is still the current action, so a late scan after Find on this network leaves the LAN list in place and does not show the manual hotspot steps.
- After a specifier join, the Chromecast address is the gateway of that joined link, or 192.168.255.249 when the link has no gateway yet. The previous network's Wi-Fi DHCP server is not used.
- Recreating the setup screen, including on rotation, keeps the WifiNetworkSpecifier request, the hotspot join, and the process bind. The recreated screen uses that join. Closing the screen releases the join and the bind.
- DESIGN F31 records that a recreated setup screen keeps the hotspot join and that the hotspot address is not taken from the previous network.

## 2026-12-21 - Chromecast setup join survives a failed specifier request and a destroyed screen

- A failed WifiNetworkSpecifier join now unregisters that request, so rotating the setup screen after a failed join does not wait on Joining with no new fail callback.
- A failed Chromecast read on a setup screen that is finishing or already destroyed no longer releases the hotspot join the recreated screen is keeping.

## 2026-12-21 - Chromecast setup can rename, join Wi-Fi, and forget a network

- From Chromecast setup the person can rename the device, join a scanned or hidden network, and forget a saved network. A secured network asks for its password, including one that is already saved. The password is encrypted to the Chromecast public_key and is not stored, logged, or shown after entry.
- On the setup hotspot the app waits until the Chromecast is connected on the target network, then saves. On the LAN path a missing reply from the old address is not the result. A failed join that returns on the setup SSID is reported, and a network added by that failed attempt is forgotten.
- A rename after a successful save is sent when the Chromecast can still be reached. A hotspot rename that drops Wi-Fi is treated as a reconnect. If this phone is casting to that Chromecast, setup warns that changing its Wi-Fi drops the cast.
- DESIGN F32, Help, the manual, and docs/privacy-draft.md describe rename, joining, the no-internet hotspot, reconnect after a rename, forgetting a saved network, and that the setup password is not stored.

## 2026-12-21 - Chromecast setup leaves the hotspot after save and finishes LAN cleanup

- After a hotspot join is saved, setup releases the hotspot bind and reaches the Chromecast at its new LAN address, so a changed name can be sent when the phone can reach the device.
- A failed LAN join that reappears on the setup SSID still forgets a newly added network when the app's hotspot join fails and the person connects to that hotspot by hand.
- Without Wi-Fi scan permission the LAN path asks again before watching for the setup SSID, and it does not offer the success confirm when that watch cannot run.
- On the LAN path, save_wifi is sent soon after connect_wifi, and confirming success saves the join on the new address when the phone can reach it, or retries the old address when the first save got no reply.

## 2026-12-21 - Chromecast LAN setup confirms the device being set up

- A LAN join now waits for the saved list from before the attempt, and it does not start when that list cannot be read.
- While the phone waits, setup keeps trying to reach the Chromecast being set up, identified by the name and address already read, and it sends save_wifi to that device on the target network.
- A setup SSID is the device name or that name followed by `.m,`. The setup join wait lasts until the join succeeds, fails, or the person leaves setup. A rename rejoin uses a scanned setup SSID and does not join the bare device name when the scan misses the renamed network.
- After the person confirms the Chromecast works, save_wifi goes to the device that answers on the target network. The old address is not retried after it already gave no reply.
- DESIGN F32 records the repeated LAN check, device identity, setup-SSID match, join wait, rename rejoin, save after confirm, and the refusal to start without the saved list.

## 2026-12-21 - Chromecast rename keep-looking yields when the phone returns on the hotspot

- After a rename rejoin shows the manual steps and keeps looking, returning on that hotspot now stops the worker loop, so the queued Chromecast read can run.
- If that keep-looking later finds the renamed setup SSID and the join succeeds, the manual steps are hidden and waitingForManualHotspot is cleared.

## 2026-12-22 - Chromecast confirmation search keeps every device that resolves

- A LAN confirmation search now runs until its deadline and keeps every Chromecast that resolves, including when another device is already at the old address.
- Discovery stops listening at that deadline and waits for resolves from that search to finish before dropping the queue, so the Chromecast being set up can still be found.
- Confirmation still accepts only the device being set up. DESIGN F32 records that search and that confirmation rule.

## 2026-12-23 - Receiver picker, picture setting, and HDMI microphone

- Cast now opens one in-app list of this phone, each live-video route Android reports, and each presentation or HDMI display. Choosing a route selects it. Choosing a display shows it. Choosing this phone stops the remote output. One remote screen at a time.
- Settings has a picture choice that defaults to the camera. On a presentation that shows the camera with no overlay, or a copy of the phone when that is chosen. A Cast or Miracast mirror still copies the phone, and the list says so.
- While a presentation or HDMI display is showing and Record audio is on, that display plays the same microphone the movie uses. Record audio off silences it. Extra microphone files stay sidecars. The chirp stays on the phone speaker. Chromecast stays on system Cast. AirPlay and DLNA stay later.

## 2026-12-23 - Help names the picture setting on the other screen

- The Cast tip now says the other screen shows the camera unless Settings asks for a copy of this phone, so Help describes the picker, the picture setting, and HDMI carrying the movie microphone.

## 2026-12-23 - Phone copy, HDMI microphone handoff, USB preview reopen, and pause

- Phone copy now composites the PreviewView or TextureView camera picture into the software bitmap, then redraws the overlay chrome, so the presentation copy includes the live picture.
- Starting a recording releases the HDMI preview microphone capture before the movie AudioRecord opens, then HDMI taps the movie microphone.
- A USB preview stall reopen calls refreshHdmiMicrophone so HDMI receives the USB movie microphone again.
- During pause the movie stays silent and TakeRecorder no longer sends live microphone frames to HDMI.

## 2026-12-23 - HDMI microphone opening, lock, USB leave, and take format

- Opening a take no longer lets an HDMI refresh start a preview capture on the microphone the movie is opening. After the take is assigned, HDMI plays the take tap.
- HDMI start, stop, offer, and refresh share locks so the UI path, the mux IO thread, and the HDMI capture thread do not overlap.
- Unplugging a USB camera, or falling back from it, refreshes HDMI onto the microphone that remains.
- A Settings movie-microphone change during a take is stored for the next take. HDMI keeps the take tap at the take sample rate and channel count.

## 2026-12-23 - HDMI follows the phone microphone after a USB leave during a take

- Unplugging or falling back from a USB camera during a take now retunes HDMI to the phone microphone format the take rolls onto.
- The take still reports the USB sample rate and channel count until that roll finishes, so HDMI no longer drops the new frames and go silent.

## 2026-12-23 - AirPlay sender in the Cast picker

- The Cast picker lists AirPlay receivers on Android 10 and later. Choosing one sends the camera picture, or a copy of the phone when that setting is chosen, and the movie microphone when Record audio is on.
- Record audio off sends silence to the AirPlay receiver. The chirp stays on the phone speaker.
- A phone that cannot load the sender omits AirPlay and still records. A failed connection leaves recording running and says the receiver did not start. A receiver that asks for a PIN gets a PIN prompt.
- While AirPlay is live, leaving the app keeps the camera up, and Exit asks whether to stop that cast. Licenses names Kite and the LGPL-3.0 license.

## 2026-12-23 - AirPlay Keep, frames, and session restore

- Exit Keep now leaves a live AirPlay session up. The service keeps sending the camera picture after the activity is gone, and a recreated screen restores that AirPlay choice.
- Choosing This phone stops AirPlay even after a recreate. Stop cancels an in-flight connect. Discovery unregisters its network callback. A failed AirPlay session clears the live output, and swiping the task away leaves AirPlay up.

## 2026-12-23 - Pin Kite and compile the AirPlay sender from the pin

- Kite is pinned at itsHenry35/Kite ac095c4658cb1cfc5949040baefa2ed0d71ef895 under third_party/kite.
- The app compiles the pinned airplay and capture Kotlin sources. The copied tree under app/src/main/kotlin/com/henry/kite is gone.
- minSdk stays 23. AirPlay still loads only on API 29 and later. Licenses still names Kite and LGPL-3.0.
- AirPlayFinder no longer calls ReceiverDiscovery.close(), because the pinned discovery class has no close method.

## 2026-12-23 - AirPlay discovery callback reuse after the Kite pin

- AirPlayFinder now keeps one ReceiverDiscovery for the process. The pinned class registers a Wi-Fi NetworkCallback in init and has no close(), so a new instance on each MainActivity recreate would leave another callback registered.
- startAirPlayFinder catches a failed ReceiverDiscovery construct, so a registerNetworkCallback throw does not leave MainActivity.onStart.

## 2026-12-23 - AirPlay take microphone, phone-copy leave, orientation, and BLE scan

- Starting a take now stops AirPlay own-capture before the movie opens the microphone on the CameraX, Camera2, and USB mux paths.
- Leaving the camera screen stops the activity AirPlay pump and clears the phone-copy flag on the session after unbind, so the receiver keeps getting a picture.
- Locked-while-live orientation treats a live AirPlay session as live. AirPlay discovery asks for the BLE scan permission and refreshes after a grant. Exit text asks about a live AirPlay session.

## 2026-12-23 - AirPlay BLE scan permission on API 29-30 and a separate scan launcher

- The manifest now declares BLUETOOTH_ADMIN through API 30, so BLE AirPlay scan can start after the fine-location grant on Android 10 and 11.
- AirPlay discovery asks for the scan permission on its own launcher. Camera, microphone, and notification results stay on the existing launcher, and a scan grant still refreshes discovery.

## 2026-12-23 - AirPlay BLE scan waits for the camera permission request

- AirPlay discovery asks for the BLE scan permission only after the camera or optional-permission request has finished.
- A cancelled scan ask leaves the ask unanswered so a later start can retry. A denied scan permission is not asked again on the next camera-screen start.
- minSdk stays 23. On API 23 through 28 the app still does not start AirPlay discovery or ask for the Bluetooth scan permission.

## 2026-12-23 - DLNA receivers in the Cast picker

- The Cast picker lists UPnP MediaRenderer devices that expose AVTransport. Discovery uses SSDP and a multicast lock, and keeps running while the camera screen is started.
- Choosing a renderer stops the previous Cast, HDMI, or AirPlay output. The phone serves one MPEG-TS stream with H.264 video and AAC audio, and SOAP control is a cleartext socket to that one renderer.
- The stream carries the camera picture by default, or a copy of the phone when that setting is chosen, and the movie microphone when Record audio is on. Record audio off sends silence. The chirp stays on the phone speaker.
- A renderer that cannot play the stream stops that output, says the TV could not play it, and leaves recording running. A live DLNA stream keeps the camera after leaving the app, and Exit asks whether to stop that cast.
- minSdk stays 23. The app does not add jUPnP, Jetty, or the Google Cast SDK.

## 2026-12-23 - DLNA discovery, AAC timestamps, parameter sets, and chunked descriptions

- SSDP discovery now waits through the MX window, so a renderer that answers after the first short socket timeout is still listed.
- The AAC encoder keeps a PCM frame until an input buffer is free, and each queued frame advances its own timestamp.
- Split H.264 codec-config buffers keep both SPS and PPS for the MPEG-TS stream.
- Chunked device descriptions are decoded by byte length, so a UTF-8 renderer name still parses.

## 2026-12-23 - DLNA Wi-Fi URL, search bind, renderer merge, and session stop

- The live DLNA URL now uses the Wi-Fi LAN IPv4. SSDP M-SEARCH and the device-description fetch bind to that same Wi-Fi network when mobile data is the default.
- Each SSDP round merges into the renderer set, so one missed reply does not drop a TV from the picker. Audio-only renderers stay out.
- Choosing another DLNA renderer stops the previous session first. A cancelled connect cannot overwrite the new stream server or SOAP the old TV.
- DLNA AAC start, stop, and nextAdts share one lock. Leaving the camera screen shuts down the finder IO executor.

## 2026-12-23 - DLNA cancelled connect, unknown video, and Wi-Fi SSDP bind

- A cancelled DLNA connect now checks the session generation around SOAP Play and stops the previous renderer if that Play still ran. Job cancel does not interrupt the blocking SOAP call.
- After audio is claimed, muxer, parameter sets, and the feed job are written only while that connect generation is still current, so a stale connect cannot reset a newer DLNA session.
- A renderer stays in the picker only when video play is confirmed. Unknown capability no longer counts as video, so an audio-only renderer stays out.
- SSDP M-SEARCH is sent only after a successful Wi-Fi bind. A failed bind or a missing Wi-Fi network skips the search, so it does not leave Wi-Fi when mobile data is the default network.

## 2026-12-24 - DLNA stale connect does not stop a newer stream

- A cancelled DLNA connect that finishes Play after a newer session has started the same renderer no longer sends AVTransport Stop, so the new stream keeps playing.
- Stopping DLNA, or choosing a different renderer, still sends Stop to the renderer being left.

## 2026-12-24 - DLNA stale URI and failed-play Stop

- AVTransport SetURI, Play, and Stop now share one lock, so a cancelled connect cannot replace the live URI after a newer Play on the same renderer.
- A failed current DLNA play clears the current renderer, so a cancelled connect that finishes Play afterward still sends Stop.

## 2026-12-24 - DLNA leave does not wait on SOAP

- Leaving or switching DLNA now updates the session and returns without waiting for SetURI, Play, or Stop.
- Those SOAP calls run on the IO scope. A Stop for the renderer being left is posted there after the halt, and still uses the stale-Stop rule so a newer Play on that same renderer is not halted.

## 2026-12-24 - DLNA same-renderer halt still sends Stop

- Re-picking the same DLNA renderer now posts a halt Stop that still reaches that renderer until the new connect claims SOAP control.
- A stale connect still skips Stop when the current session is playing that same renderer, so a newer Play is not halted.
