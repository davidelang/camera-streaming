# ios-hybrid build type

iOS apps built mostly on Linux. The app logic lives in Swift packages that build and test on
Linux (agents do this). A thin SwiftUI layer and the Xcode-only steps (simulator build, signed
archive, App Store Connect upload) run on a Mac over ssh, started by a person. The Mac can be a
VM, a cloud Mac or borrowed time on a Mac mini: it needs Xcode and an ssh login, and nothing is
installed on it.

Installed into the project root by `deploy-orchestration` (project-facts.md
`- **Build type:** ios-hybrid`) or `clone-orchestration-project --build-type ios-hybrid`:

| file | runs on | who | what |
|---|---|---|---|
| `build_app` | Linux (+ Mac stages over ssh) | agents: Linux stages; ios_mac_users: Mac stages | commit, build, test, lint, `builds` tag; `--mac-build`, `--archive` |
| `deploy` | Linux -> Mac over ssh | ios_mac_users | `--testflight`: upload the archived .ipa |
| `ios-mac` | Mac (copied per run) | - | xcodegen, xcodebuild, altool; `./ios-mac check -H HOST` from Linux |
| `ios-new-app` | Linux | anyone, once | creates the skeleton from `ios-template/` |
| `ios-template/` | - | - | skeleton files (copied once; the project owns its copy) |

Linux tools: `tools/install-ios-tools` in orchestration-example (Swift toolchain with
swift-format, the macOS XcodeGen binary for the Mac, optionally xtool and its Darwin SDK). It
prints download and disk sizes first and stops if space is short; then set
`ios_tools_dir=` in project.config to the prefix it prints.

## Project layout (ios-new-app NAME BUNDLE_ID)

```
project.yml                      XcodeGen spec (name, bundle id, MARKETING_VERSION, Info.plist keys)
.swift-format                    lint settings (2-space indent, 120 columns)
Packages/<NAME>Core/             pure Swift: models, view models (@Observable), storage, networking
  Sources/<NAME>Core/  Tests/<NAME>CoreTests/   (swift-testing; run on Linux)
App/Package.swift                <NAME>UI: the SwiftUI views (iOS 17), depends on <NAME>Core
App/Sources/<NAME>UI/
App/Main/                        the app target: @main App struct, Assets.xcassets (AppIcon)
```

Only `Packages/*` are built and tested on Linux (no UIKit/SwiftUI there). `App/` compiles on
the Mac, or on Linux with `--ui` when the Darwin SDK is installed (xtool; no asset catalogs,
no Apple-only macros such as SwiftData). Add a 1024x1024 PNG to
`App/Main/Assets.xcassets/AppIcon.appiconset` (and its file name to its Contents.json) before
the first archive: App Store Connect rejects an app without an icon.

Porting an Android app: Gradle modules -> targets in `Packages/<NAME>Core` (or more packages
under `Packages/`); ViewModel -> `@Observable` class in Core; Room -> a storage protocol in Core
with a SQLite implementation (e.g. GRDB) rather than SwiftData (Apple-only, not testable on
Linux); Retrofit/OkHttp -> URLSession (FoundationNetworking on Linux); coroutines/Flow ->
async/await and AsyncSequence; JUnit -> swift-testing (`@Test`, `#expect`); Compose -> SwiftUI
in `App/`.

## Flow

1. Agents (coder_user): `./build_app --standard "msg" <paths>` commits the paths, then for every
   tracked `Packages/<Name>/Package.swift`: `swift build`, `swift test` (when `Tests/` exists),
   then `swift format lint --strict` on all tracked `*.swift` (not `ios-template/`), then moves
   the `builds` tag (`<branch>/builds` off master). Never `--mac-build`, `--archive` or `deploy`.
2. A person (in ios_mac_users, default primary_user), on master:
   `./build_app --mac-build` (optional check that the whole app compiles) and
   `./build_app --archive`. Both run the Linux stages first (as coder_user in multi-user mode),
   then over ssh: copy `git archive HEAD` to `<ios_mac_dir>/runs/<name>-<sha>-<pid>`, copy
   XcodeGen to `<ios_mac_dir>/tools/` (once per version), run `ios-mac`, copy `out/` back to
   `ios-build/<stage>/` (also on failure, with logs), delete the run directory.
   `--archive` also copies the API key into the run directory for the duration of the run,
   archives with automatic signing (`-allowProvisioningUpdates` + the key), exports an
   App Store Connect .ipa, and records commit, build number and sha256 in `ios-build/archive.json`.
3. The same person: `./deploy --testflight --dry-run` (altool `--validate-app`), then
   `./deploy --testflight` (altool `--upload-package`). It refuses an archive that is not from
   HEAD or whose .ipa changed, and moves the local `testflight` tag after the upload.

Version numbers: `MARKETING_VERSION` in project.yml is the user-visible version (edit and
commit it to release a new version). The build number is `git rev-list --count HEAD`, so it
rises with history without a commit; `git describe` lands in Info.plist as `GitDescribe`.

Letting agents run the Mac stages later: add coder_user to `ios_mac_users`, give coder_user an
ssh login to the Mac (its own ~/.ssh/config entry for ios_mac_host) and read access to the API
key. Nothing else changes: the Mac stages already run as whoever is in that list.

## project.config keys

```
ios_tools_dir=/home/dlang/.local/share/ios-hybrid   # tools/install-ios-tools prefix (else swift on PATH)
ios_swift_sdks_dir=/home/dlang/.swiftpm/swift-sdks   # build_app --ui only (xtool's Darwin SDK)
ios_mac_host=mac-mini            # ssh destination; user, port, key in ~/.ssh/config
ios_mac_dir=ios-hybrid           # on the Mac, relative to its home (default ios-hybrid)
ios_mac_users=dlang              # who may run --mac-build, --archive, deploy (default primary_user)
ios_team_id=ABCDE12345           # Apple Developer team ID (--archive)
ios_asc_key_id=XYZ123ABCD        # App Store Connect API key ID (--archive, deploy)
ios_asc_issuer_id=69a6de7e-...   # its issuer ID
ios_asc_key_path=/home/dlang/keys/AuthKey_XYZ123ABCD.p8   # the .p8, not world-readable
ios_asc_app_id=1234567890        # the app's Apple ID in App Store Connect (deploy upload)
```

Single-user mode (no project.config): pass the same lines in a file with `--ios-config FILE`.
The API key: App Store Connect > Users and Access > Integrations > Team Keys, role Admin
(automatic signing with the key creates certificates and profiles; whether App Manager is
enough for that is not verified yet). Create the app
record in App Store Connect (bundle id registered under Identifiers) before the first upload.

## The Mac

Needs: macOS with Xcode (license accepted: open Xcode once on the Mac; iOS platform installed: Xcode > Settings > Components or
`xcodebuild -downloadPlatform iOS`), an ssh login with a key (BatchMode: no password prompts),
and a login keychain that can be unlocked (archive prompts once on a terminal if it is locked).
Signing certificates and profiles are created by automatic signing with the API key. Check it
from Linux: `./ios-mac check -H <host>` (runs over ssh, writes nothing on the Mac).

Disk on the Mac (plan 30-40 GB free):

| item | size |
|---|---|
| Xcode 27 (download .xip 3.1 GB) | ~4 GB on disk (APFS compressed; 10.3 GB of files) |
| iOS platform (device SDK) | included with current Xcode / a few GB if downloaded separately |
| iOS Simulator runtime | ~8 GB each; only for running simulator UI tests (not used yet; `--mac-build` uses the generic simulator destination and needs no runtime) |
| DerivedData (`<ios_mac_dir>/DerivedData/<app>`) | 5-30 GB per app, grows; delete it when space runs low |
| run directories, archives | a few hundred MB per run, deleted at the end of each run |
| XcodeGen (`<ios_mac_dir>/tools`) | 15 MB |

## Notes and sources

- Swift on Linux: tarball from download.swift.org, verified with its PGP signature against
  https://www.swift.org/keys/all-keys.asc (https://www.swift.org/install/linux/). Distro
  packages per release come from the swift-docker Dockerfiles
  (https://github.com/swiftlang/swift-docker). swift-format ships in the toolchain since 6.0.
- `--build-system native`: Swift 6.4's default build engine (Swift Build) starts the compiler
  without TMPDIR, so macro expansions (`@Observable`, `#expect`) go to
  /tmp/swift-generated-sources whatever TMPDIR says (measured here). build_app and the
  installer use the native engine (deprecated, still shipped), which honours TMPDIR, so nothing
  lands in /tmp. SwiftPM still creates an empty `~/.swiftpm` in the build user's home.
- XcodeGen runs on the Mac: the Linux build of 2.46.0 does not work with Swift 6
  (https://github.com/yonaskolb/XcodeGen/pull/1517); the macOS release binary is copied over.
- xtool (https://xtool.sh, https://github.com/xtool-org/xtool) builds a Darwin Swift SDK on
  Linux from Xcode.xip for `--ui`; it cannot sign for App Store or upload, so the Mac does that.
- Upload: `xcrun altool --upload-package` with an API key
  (https://developer.apple.com/help/app-store-connect/manage-builds/upload-builds); altool is
  deprecated for notarization only. Exporting with `destination=upload` and an API key is not
  supported by xcodebuild, so export and upload are separate steps.
- Signing: `xcodebuild archive -allowProvisioningUpdates -authenticationKeyPath/-ID/-IssuerID`
  (`man xcodebuild`), export method `app-store-connect`.

Open questions: uploading from Linux with Transporter instead of the Mac; reading the latest
build number from App Store Connect instead of the commit count; simulator UI tests (need a
runtime); release tags beyond `testflight`.
