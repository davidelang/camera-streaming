# Camera Cast

Camera Cast shows the phone camera. The picture is the frame being recorded. It keeps that shape, anchored to the top and right, and nothing is clipped. The picture is fit to the full screen and is not shrunk to leave a column. With full screen off, the controls stay open only when that picture cannot grow any further and the leftover band is still at least one column on both sides. The band is on the left in landscape and along the bottom in portrait. Otherwise the controls start hidden. Full screen uses the whole screen as the edges. It does not crop the picture. The controls sit in one column on top of it. Those stay hidden until you double-tap, then hide again after the time in Settings. The phone picture does not shrink when the controls open. One recording is one movie in Movies / Camera Cast.

## Record and stop

With full screen off, the controls stay open only when the picture is already as large as it can be and the leftover is still one column on both sides. Otherwise, and with full screen on, tap the preview twice to show or hide the controls. The filled circle starts a movie from the preview and resumes after a pause. During a recording that same button is two bars, and it pauses. The square finishes the movie and stays on the preview. The next record starts a new movie.

A small orange dot at the top-left of the phone picture is lit while recording, including while paused, while a separate camera screen is showing, and while a cast or cable is mirroring this phone and Camera Cast is in front. It is not lit while you are only aiming. It is not on a separate camera screen, and it is not in the movie.

Exit saves an open movie, then leaves the app. Exit asks whether to stop a live AirPlay session or a live DLNA stream as well as a wireless cast. Stop casting starts selected. Keep casting leaves the cast on. If the cast stays on, confirm that it is continuing, then the movie is saved and the app leaves. A cable display does not ask. A phone-wide mirror then shows the rest of the phone. From the preview, Exit leaves and does not delete a movie.

Volume Up, pressed twice quickly, starts from the preview. While recording, the same double-press pauses or resumes. Hold Volume Up to stop and finish the movie. Holding Volume Up does not start a recording.

The notification can pause, resume, and stop, and it opens the app.

## Sync mark

A recording starts with a chirp and a white flash. This is the sync mark. It does not repeat on resume.

The chirp plays once from the phone speaker after the movie has started. Pause, resume, and a lens switch do not play it again. The white flash is the screen. It is not part of the saved movie. If the camera has a torch, it lights for the same moment, and that light is not drawn into the movie.

## Zoom

Pinch with two fingers to zoom. A short press of Volume Up zooms in. A short press of Volume Down zooms out. Volume Down pressed twice does nothing. Two fingers that do not spread do nothing.

The overlay shows the current zoom as a bar. Dragging that bar does nothing. -- and ++ each move one sixth of the way from the nearest zoom to the farthest. Six presses of ++ from the nearest zoom reach the farthest. - and + move the smallest step that changes the picture.

With advanced cameras off, or with rear lenses as one camera, zoom can reach the phone’s other rear lenses. A small circle at the left edge means a wider lens. A circle at the right edge means a longer lens. The circle fades after a few seconds and comes back the next time you pinch at that limit. It is not a button, and it is not part of the saved movie. With each lens listed, zoom stays on the lens you picked, and those circles do not show.

## Switch camera

The back camera is the default. Advanced cameras is off. On the back camera the overlay button says Front. On the front camera it says Back. That tap switches facing. When the phone has more than the main rear lens, those lenses are their own short buttons under it. Settings can also select the front camera.

Turn on Advanced cameras and that same button is the only camera control. It opens a list, which is the default, or it cycles through the cameras. No extra camera buttons are added. Rear lenses as one camera is on. The list is then the rear camera and the front camera. Zoom and the three-finger switch still move across the rear lenses, and the lens circles can show. Turn that setting off and the list names each rear lens the phone can open on its own. The name is the facing plus wide, main, or long, or the focal length when the camera reports one. A physical lens is listed only when it can be opened on its own and it is not already listed. Zoom and the three-finger switch stay on the picked lens. Plug in a USB video camera and it is added to this list without restarting, under its product name, or USB camera when the name is empty. It is listed when rear lenses are one camera and when each lens is listed. A USB device that is not a video camera is not listed. Unplugging it removes it. The permission prompt appears only when you pick that camera. If you refuse, it stays in the list and the next pick asks again. Advanced cameras off does not open a USB camera. That camera uses its own zoom. Rear lenses as one camera still has one rear entry, and zoom still moves across those lenses while that entry is selected.

A thermal camera has a tall mode, twice the height of its picture, with one temperature for each pixel in the lower half. Camera Cast opens that tall mode. The phone, the saved movie, and a separate camera screen show those temperatures as a colour picture, with a bar labelled with the coldest and hottest in that frame and a crosshair that starts in the centre. Tap once to move the crosshair. A thermal camera does not focus. The controls, the lens circles, and the orange dot are not part of that picture. Blank frames at the start are skipped. On a 0bda:5840 camera, the first 3.3 seconds are skipped.

Double-tap with three fingers, with little movement, to switch toward the better lens in the last pinch direction while rear lenses are one camera. When each lens is listed, that double-tap stays on the lens you picked. You can also pick a lens on the overlay.

Digital zoom on the current lens works while the movie is being written. A facing change, or a lens change that cannot stay inside the current capture, is refused from Settings while frames are being written. The three-finger switch and the overlay lens control still work: the picture is black while the camera reopens, the audio keeps running, and the movie continues. If the new camera’s size or shape is different, that continues in the next part at the new camera’s frame rate.

## Pause

Pause keeps the movie clock moving. The paused part of the file is blank and silent. Resume does not play a sound.

The phone preview stays live during pause so you can aim. Turn on “Blank the picture while paused” in Settings to blank a screen. The file is blank during every pause either way.

With that setting off, the phone and a separate camera screen both stay live. With it on, a separate camera screen goes blank and the phone stays live. With it on and no separate camera screen, the phone goes blank. A TV that is only a copy of the phone shows that blank phone.

## Settings

Open Settings from the overlay.

Chromecast setup is in Settings. Use it to join a Chromecast setup network, or to find a Chromecast already on this phone's network. If Android says the setup network has no internet, stay connected. From that screen you can rename the Chromecast, join a Wi-Fi network, and forget a saved network. A secured network asks for its password, including a network that is already saved. If a rename drops the setup network, reconnect to the renamed network and continue.

Orientation defaults to Landscape (either way). The list is Landscape, Landscape locked while live, Portrait, Portrait locked while live, Any, Any locked while live, and Match the external display. Live means recording or sending a picture to another screen. The movie’s orientation is fixed when you start.

File name defaults to CameraCast. The saved file adds the date and a part number. Spaces are allowed. A change applies to the next recording.

Split every N GB is off. A full disk and a FAT volume also start the next part.

Video codec defaults to H.264. HEVC and AV1 appear when the phone has a hardware encoder for them. Those two are less widely editable. Video bitrate defaults to Auto. Rate control defaults to variable. Constant bitrate can make a pause start the next part. Audio bitrate defaults to Auto.

Location in video is off. Turn it on and the phone asks to use location while Camera Cast is open. If you refuse, the setting turns off. A recent fix is stored in the movie file. It is not stored in the timeline. The location travels with the file when you share it.

Record audio is on. The movie has one audio track. With no explicit choice, that track is the phone microphone, or the USB camera's own audio when that camera is selected and its audio opens. You can choose any microphone the phone lists, and the USB camera's audio when that camera is open. If the one you chose cannot be opened, the movie uses the phone microphone and the status says so. If you deny the microphone, Camera Cast still records the movie and warns you once. The track is then silent except for the chirp. The chirp file is unchanged. The chirp is not mixed into a USB track or any other microphone that is not the phone's built-in microphone. HDMI, a presentation, AirPlay, and DLNA play that same microphone. Record audio off silences the movie and the TV. Extra microphone files are not sent to the TV. The chirp stays on the phone speaker.

Record other microphones is off, and it is separate from advanced cameras. Turn it on and each chosen microphone other than the movie's is saved as its own file, named with the take. Those files are not inside the movie. A pause writes silence into each of them for the blank span. One that cannot be opened is skipped, and the status names it. The movie keeps recording. A change applies to the next recording. With record audio off, those extra files are not written.

Save raw temperatures is off. Turn it on before recording and a thermal camera also stores the temperatures in a separate file named with the take. The colour movie is still saved. A pause does not store temperatures for the blank part. With the setting off, only the colour movie is written.

Raise the volume for the sync mark is on. When the music volume is below 70 percent, Camera Cast raises it to 70 percent for the chirp and then puts the previous volume back.

Recording size starts at the highest size the active camera can record. You can choose a lower cap. The movie is not scaled to a TV.

Blank the picture while paused is off. Match the preview to the TV is off. Turn that on to lower the preview resolution while a separate camera picture is showing. It does not change the picture’s shape, and it does not change the saved movie. With no separate camera picture, it does nothing to the preview.

Picture on the other screen defaults to the camera picture. On a presentation, that shows the camera with no controls. Choose a copy of this phone to draw the phone screen on that presentation. A Cast or Miracast route that Android only offers as a mirror still copies the phone. AirPlay and DLNA send that same picture choice.

The picture matches the frame being recorded. Settings does not switch that frame to 4:3.

The screen stays on during preview and recording.

Advanced cameras is off. Turn it on and the camera button opens a list or cycles. Rear lenses as one camera stays on, so zoom still moves across the rear lenses. Turn that off to list each lens and keep zoom on the one you pick.

Full screen is off. Turn it on and the picture uses the whole screen as its edges, still the recorded frame’s shape, with nothing clipped. The controls then sit on top of the picture, hidden until you double-tap. The phone picture does not shrink when the controls open.

Hide the controls is on. With full screen on, they hide after 5 seconds. You can change that number of seconds. Turn hide the controls off and, in full screen, the panel stays until you double-tap. Touching a control starts the timer again. With full screen off, the controls stay only when the leftover is still one column on both sides. Otherwise they hide the same way.

## Help

Help is a list of tips. Tap a tip to read that one sentence. One button opens this manual. Help does not start or stop a recording.

## On a TV

Camera Cast can show the camera on another screen. The recording does not stop or pause when that screen is connected or removed. The chirp still plays from the phone speaker. It is not sent to the TV. HDMI, a presentation, AirPlay, and DLNA play the same microphone the movie uses. Record audio off makes that display silent.

Cast, on the overlay, opens one list of this phone, each Cast or Miracast receiver Android reports, each presentation or HDMI display, each AirPlay receiver this phone can see, and each DLNA or UPnP TV this phone can see. Choose a receiver to show it. Choose this phone to stop the remote output. One remote screen is used at a time. A Cast or Miracast route that only copies the phone says so. Chromecast stays on the phone's own Cast. AirPlay is in that Cast picker. A phone that cannot load AirPlay still records. If the receiver asks for a PIN, Camera Cast asks for that PIN. DLNA TVs are in that Cast picker. Some TVs cannot play the live stream. If a TV cannot play it, Camera Cast says so and recording continues.

If the chosen screen can show its own picture, the TV shows the live camera in the recorded frame’s shape, anchored top-right, with nothing clipped, unless Settings asks for a copy of this phone. That camera picture has no controls, no lens circles, no orange dot, and no white flash. The phone still shows the live camera. The phone picture does not shrink when the controls open. The TV picture is not cropped to fill the screen.

The overlay says camera or mirror.

- camera. This phone is showing the camera, or another screen has its own camera picture.
- mirror. A wireless display or a cable is copying this phone, not showing a separate camera picture.

## About

Camera Cast records the camera, not a picture of the buttons. Help is a list of short tips. About shows the app name, the version, the licenses, and a way to open this manual. Close leaves this manual.

The display name is Camera Cast. This copy is in English.
