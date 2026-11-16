---
name: ios-hybrid
description: >
  iOS work in an ios-hybrid project: porting Android code to Swift packages, mapping modules and
  screens, app icon, Info.plist permission strings, privacy manifest, App Store metadata, and
  what agents may run (Linux) versus what David runs (Mac, archive, TestFlight).
when-to-use: "iOS, Swift, SwiftUI, port the Android app, app icon, privacy manifest, usage description, App Store, TestFlight"
---

# ios-hybrid

Layout (from ./ios-new-app; details in build-examples/ios-hybrid/README.md of canon):
`Packages/<Name>Core` pure Swift logic + tests, `App/Sources/<Name>UI` SwiftUI, `App/Main` the
@main app, assets, `PrivacyInfo.xcprivacy`; `project.yml` (XcodeGen; never commit an .xcodeproj);
`buildNumber.txt`.

## What agents run, what they don't
- Run `./build_app` (Linux stages: swift build, swift test, swift format lint on every package).
  `--ui` only when `ios_swift_sdks_dir` is set. That is the only build/test command.
- Never run `--mac-build`, `--archive` or `./deploy`; they are David's (ios_mac_users) and refuse
  others. Keys (David's): ios_asc_* = App Manager key on Linux (build number, upload);
  ios_signing_* = Admin key, only for signing on the Mac. Never read or copy either key, never
  edit `buildNumber.txt` (`--archive` sets it from App Store Connect), never commit generated
  paths.
- Core packages run on Linux: Foundation and Observation only (swift-corelibs-foundation). No
  UIKit, SwiftUI, Combine, SwiftData, CoreData, os.log there; such code goes in the UI package.
  New SwiftPM dependencies need David's approval and must build on Linux.

## Porting an Android app
1. Inventory first, in the plan: Gradle modules, screens (Activities, Fragments, Compose
   destinations, nav graph), data (Room entities, prefs, files, network), permissions, strings.
   Map each to its target: logic -> `<Name>Core`; screen -> one SwiftUI view in `<Name>UI`.
2. Port logic and its JUnit tests together into Core (swift-testing, under `Tests/`);
   same inputs, same outputs. Keep Android names so the two code bases stay comparable.
3. Mapping: data class -> `struct` (Codable, Equatable, Sendable); sealed class -> `enum` with
   associated values; ViewModel -> `@Observable` class in Core (tested on Linux);
   coroutines/Flow -> async/await, AsyncSequence; Retrofit/OkHttp -> URLSession
   (FoundationNetworking on Linux); Room -> a storage protocol in Core with a SQLite
   implementation (not SwiftData: Apple-only); SharedPreferences -> UserDefaults; JUnit ->
   swift-testing (`@Test`, `#expect`); Compose/Activities -> SwiftUI views in `<Name>UI`,
   Navigation -> `NavigationStack`, LazyColumn/RecyclerView -> `List`; strings.xml -> a String
   Catalog (`Localizable.xcstrings`) in App/Main; WorkManager -> BGTaskScheduler (ask first).
4. Commit in small steps with `./build_app "message" files...`; every step must pass Linux tests.

## Before the first archive (checklist for David; agents prepare the files)
- App icon: one 1024x1024 PNG, sRGB, no alpha channel, square (iOS rounds it). Put it in
  `App/Main/Assets.xcassets/AppIcon.appiconset/` and add `"filename"` to its Contents.json
  entry. From Android: flatten the adaptive icon's foreground over its background.
- Permission strings: every protected API needs its NS...UsageDescription, or the app crashes on
  use and the upload is rejected (ITMS-90683). Add them in project.yml under
  `targets.<Name>.info.properties`, e.g. NSCameraUsageDescription,
  NSLocationWhenInUseUsageDescription, NSPhotoLibraryUsageDescription,
  NSMicrophoneUsageDescription, NSContactsUsageDescription, NSBluetoothAlwaysUsageDescription.
  Map from AndroidManifest `<uses-permission>`; say why the app needs it, in the user's terms.
- Privacy manifest `App/Main/PrivacyInfo.xcprivacy`: list each required-reason API used under
  NSPrivacyAccessedAPITypes, e.g. UserDefaults (NSPrivacyAccessedAPICategoryUserDefaults,
  CA92.1), file dates/sizes in the app container (NSPrivacyAccessedAPICategoryFileTimestamp,
  C617.1), boot time for elapsed time (NSPrivacyAccessedAPICategorySystemBootTime, 35F9.1),
  free-space check before writing (NSPrivacyAccessedAPICategoryDiskSpace, E174.1). Data that
  leaves the device goes in NSPrivacyCollectedDataTypes and in App Store Connect's App Privacy.
- `ITSAppUsesNonExemptEncryption` is false in project.yml; change it only with David.
- Store metadata (David enters it in App Store Connect; agents draft it from the Play listing):
  name and subtitle (30 characters each), promotional text (170), description (4000),
  keywords (100, comma-separated), support URL, privacy policy URL (required), category, age
  rating, screenshots in the iPhone sizes App Store Connect asks for.
- Version: MARKETING_VERSION in project.yml. The build number is never edited by hand.
