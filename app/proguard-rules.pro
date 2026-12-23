# Release review: one keep rule. R8 sees every Kotlin name this app uses.
# UsbNative is the exception: libcameracastusb.so looks the class up by name.
#
# Manifest android:name entries are CameraCastApp, MainActivity, ManualActivity,
# HelpActivity, AboutActivity, LicensesActivity, SettingsActivity, and SessionService.
# AGP keeps those.
# Layouts name androidx.camera.view.PreviewView and com.google.android.material views
# (AppBarLayout, MaterialToolbar, MaterialButton, MaterialCardView, MaterialSwitch,
# LinearProgressIndicator, TextInputLayout, TextInputEditText, MaterialAutoCompleteTextView).
# Those libraries ship consumer rules.
# No Class.forName, getDeclaredMethod, getField, or load-by-name.
# MediaRouter.Callback in MainActivity, and the screen and battery BroadcastReceivers
# in SessionService, are anonymous classes created by those kept components. Their methods
# override the framework. The same is true of the other anonymous callbacks created there
# (ServiceConnection, DisplayListener, OnBackPressedCallback, TextWatcher,
# OnItemClickListener, Runnable): the kept component constructs them, and they override
# the framework.
# ManualActivity opens the asset manual.md with a string literal. LicensesActivity opens
# apache-2.0.txt, libusb-lgpl-2.1.txt, and libuvc-bsd.txt the same way. Resource shrinking does not remove assets.
# UsbNative is called by name from libcameracastusb.so.
-keep class com.davidlang.cameracast.UsbNative { native <methods>; }
# SettingsStore uses SharedPreferences keys written next to the reads. S() reads a
# generated sentence id and formats the English sentence when no context is installed.
# It does not look up a class.
# Notification actions are string constants on SessionService, compared in that same class.
# This app does not depend on Media3. No CameraX, Media3, or AndroidX keep rules.
# The play flavor's Play Billing library ships its own consumer rules. TipSection calls it
# directly, with no reflection. No billing keep rules.
# JmDNS uses reflection over its own service info classes.
-keep class org.jmdns.** { *; }
-dontwarn org.jmdns.**
# BouncyCastle registers providers by name.
-keep class org.bouncycastle.jcajce.provider.** { *; }
-dontwarn org.bouncycastle.**
