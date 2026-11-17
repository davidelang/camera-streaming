# ios-hybrid build type

iOS apps built mostly on Linux. The app logic lives in Swift packages that build and test on
Linux (agents do this). A thin SwiftUI layer and the Xcode-only steps (simulator build, signed
archive and .ipa export) run on a Mac over ssh, started by a person. Everything that talks to
App Store Connect (build numbers, the TestFlight upload) runs on Linux, so any Linux machine
with the key can build and deploy. The Mac can be a VM, a cloud Mac or borrowed time on a Mac
mini: it needs Xcode and an ssh login, and nothing is installed on it.

Installed into the project root by `deploy-orchestration` (project-facts.md
`- **Build type:** ios-hybrid`) or `clone-orchestration-project --build-type ios-hybrid`:

| file | runs on | who | what |
|---|---|---|---|
| `build_app` | Linux (+ Mac stages over ssh) | agents: Linux stages; ios_mac_users: Mac stages | commit, build, test, lint, `builds` tag; `--mac-build`, `--archive` |
| `deploy` | Linux | ios_mac_users | `--testflight`: upload the archived .ipa (App Store Connect API) |
| `asc-publish` | Linux | build_app, deploy | App Store Connect API client: highest build number, build upload |
| `ios-mac` | Mac (copied per run) | - | xcodegen, xcodebuild; `./ios-mac check -H HOST` from Linux |
| `ios-new-app` | Linux | clone, once | creates the app from `ios-template/` (clone runs it in master) |
| `ios-template/` | - | - | skeleton files (copied once; the project owns its copy) |
| `.grok/skills/ios-hybrid/SKILL.md` | - | agents, on demand | porting, icon, permission strings, privacy manifest, store metadata |
| `.cursor/skills/ios-hybrid/SKILL.md` | - | Cursor agents | the same skill, generated: edit the .grok file, run canon's `tools/gen-cursor-skill`, commit both |

Linux tools: `tools/install-ios-tools` in orchestration-example (Swift toolchain with
swift-format, the macOS XcodeGen binary for the Mac, optionally xtool and its Darwin SDK). It
prints download and disk sizes first and stops if space is short; then set
`ios_tools_dir=` in project.config to the prefix it prints. `asc-publish` needs only python3
and openssl (as `play-publish` does), nothing to install.

The skill: iOS knowledge agents need only sometimes (porting Android code, icon, Info.plist
permission strings, privacy manifest, store metadata, what agents may run) is the ios-hybrid
skill, loaded on demand; project-facts.md carries a one-line pointer to it. Grok and Cursor
agents get the same text: the Cursor copy is generated from the Grok file by canon's
`tools/gen-cursor-skill` (which drops the Grok-only frontmatter keys), and tools/test-ios-hybrid
fails if the copy is stale.

## Project layout (ios-new-app NAME BUNDLE_ID; clone-orchestration-project runs it in master)

```
project.yml                      XcodeGen spec (name, bundle id, MARKETING_VERSION, Info.plist keys)
.swift-format                    lint settings (2-space indent, 120 columns)
Packages/<NAME>Core/             pure Swift: models, view models (@Observable), storage, networking
  Sources/<NAME>Core/  Tests/<NAME>CoreTests/   (swift-testing; run on Linux)
App/Package.swift                <NAME>UI: the SwiftUI views (iOS 17), depends on <NAME>Core
App/Sources/<NAME>UI/
App/Main/                        the app target: @main App struct, Assets.xcassets (AppIcon),
                                 PrivacyInfo.xcprivacy (privacy manifest)
buildNumber.txt                  the build number (CFBundleVersion); build_app --archive sets it
```

Only `Packages/*` are built and tested on Linux (no UIKit/SwiftUI there). `App/` compiles on
the Mac, or on Linux with `--ui` when the Darwin SDK is installed (xtool; no asset catalogs,
no Apple-only macros such as SwiftData). Add a 1024x1024 PNG to
`App/Main/Assets.xcassets/AppIcon.appiconset` (and its file name to its Contents.json) before
the first archive: App Store Connect rejects an app without an icon.

Porting an Android app, the icon, permission strings, the privacy manifest and store metadata:
the ios-hybrid skill (`.grok/skills/ios-hybrid/SKILL.md`).

## Flow

1. Agents (coder_user): `./build_app --standard "msg" <paths>` commits the paths, then for every
   tracked `Packages/<Name>/Package.swift`: `swift build`, `swift test` (when `Tests/` exists),
   then `swift format lint --strict` on all tracked `*.swift` (not `ios-template/`), then moves
   the `builds` tag (`<branch>/builds` off master). A failing package does not stop the others:
   every package is built and tested, the lint runs, and then every failure is listed together
   (with the failing-test lines from `<pkg>/.build/build_app-test.log`) and the run exits 1
   with the tag unmoved; `--ui` and the Mac stages do not run. Never `--mac-build`, `--archive` or `deploy`.
2. A person (in ios_mac_users, default primary_user), on master:
   `./build_app --mac-build` (optional check that the whole app compiles) and
   `./build_app --archive`. Both run the Linux stages first (as coder_user in multi-user mode),
   then over ssh: copy `git archive HEAD` to `<ios_mac_dir>/runs/<name>-<sha>-<pid>`, copy
   XcodeGen to `<ios_mac_dir>/tools/` (once per version), run `ios-mac`, copy `out/` back to
   `ios-build/<stage>/` (also on failure, with logs), delete the run directory.
   `--archive` first asks App Store Connect (from Linux, as the invoker: `asc-publish
   --max-build-number`) for the app's highest build number; the Linux stages set
   `buildNumber.txt` to that + 1 and commit it alone ("buildNumber N (app store build)").
   On the Mac it copies the signing key into the run directory for the duration of the run,
   archives with automatic signing (`-allowProvisioningUpdates` + the key), exports an
   App Store Connect .ipa (`destination=export`: the Mac uploads nothing), and records commit,
   build number and sha256 in `ios-build/archive.json`.
3. The same person, on Linux: `./deploy --testflight --dry-run`, then `./deploy --testflight`.
   `asc-publish --upload` checks the .ipa (its Info.plist against archive.json, the app's
   bundle id in App Store Connect, the build number unused), then uploads it with the App Store
   Connect API (`POST /v1/buildUploads`, `POST /v1/buildUploadFiles`, the returned upload
   operations, `PATCH` uploaded=true) and polls the build upload until COMPLETE or FAILED (30
   minutes at most; still processing then is a failure: exit 1, no tag). The upload is recorded
   in `ios-build/archive/upload.json`, so running deploy again with the same .ipa waits for that
   upload instead of uploading twice. The dry run stops after the checks. deploy refuses an archive that is not
   from HEAD or whose .ipa changed, and moves the local `testflight` tag after the upload.

Version numbers: `MARKETING_VERSION` in project.yml is the user-visible version (edit and
commit it to release a new version). The build number comes from App Store Connect, as the
Android versionCode comes from Play: highest over all builds and build uploads of the app (any
version; non-integer numbers are ignored with a warning) + 1, committed in `buildNumber.txt`,
so archives from several machines never collide. A failed archive leaves the bump commit (gaps
are fine). `--mac-build` uses `buildNumber.txt` as it is. `git describe` lands in Info.plist as
`GitDescribe`.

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
ios_asc_key_id=XYZ123ABCD        # App Manager team API key ID (build number, upload; Linux only)
ios_asc_issuer_id=69a6de7e-...   # its issuer ID
ios_asc_key_path=/home/dlang/keys/AuthKey_XYZ123ABCD.p8   # the .p8, not world-readable
ios_asc_app_id=1234567890        # the app's Apple ID (App Information page; --archive, deploy)
# the signing key: an Admin team key, only for signing on the Mac (see Roles)
ios_signing_key_id=ABC987ZYXW
ios_signing_key_issuer_id=69a6de7e-...
ios_signing_key_path=/home/dlang/keys/AuthKey_ABC987ZYXW.p8
```

Single-user mode (no project.config): pass the same lines in a file with `--ios-config FILE`.
Create the app record in App Store Connect (bundle id registered under Identifiers) before the
first `--archive`: the build-number query needs ios_asc_app_id.

Roles (App Store Connect > Users and Access > Integrations > Team Keys; a team key has a role
and no further permissions):
- Build number and upload (Linux): **App Manager is enough.** Apple's upload page lists
  "Required role: Account Holder, Admin, App Manager, or Developer"
  (https://developer.apple.com/help/app-store-connect/manage-builds/upload-builds, with "You can
  upload your app binary with the App Store Connect API"), and App Manager can view builds
  (https://developer.apple.com/help/app-store-connect/reference/account-management/role-permissions).
- Signing on the Mac: **a separate Admin key, used for nothing else** (David's decision). Cloud
  signing with an API key needs a role Apple names for cloud-managed certificates: "Additional
  permissions are available in App Store Connect to enable Admins and Developers to sign apps
  and software with these certificates"
  (https://developer.apple.com/help/account/certificates/cloud-managed-certificates); App
  Manager is not named.

Standard setup, two team keys:

| key | role | config keys | used by | where |
|---|---|---|---|---|
| upload key | App Manager | `ios_asc_key_id`, `ios_asc_issuer_id`, `ios_asc_key_path` | build-number query, upload | Linux only |
| signing key | Admin | `ios_signing_key_id`, `ios_signing_key_issuer_id`, `ios_signing_key_path` | automatic (cloud) signing in `--archive` | copied to the Mac run dir for the run, then deleted |

If the ios_signing_* keys are unset, `--archive` signs with the ios_asc_* key and prints a NOTE
that it must then be Admin; when that archive fails it prints a hint to set ios_signing_*. The
fallback stays for single-key setups; the role cannot be read beforehand (team keys show their
role only in App Store Connect). Not tested against Apple yet: no key exists.

## The Mac

Needs: macOS with Xcode (license accepted: open Xcode once on the Mac; iOS platform installed: Xcode > Settings > Components or
`xcodebuild -downloadPlatform iOS`), an ssh login with a key (BatchMode: no password prompts),
and a login keychain that can be unlocked (archive prompts once on a terminal if it is locked).
Signing certificates and profiles come from automatic (cloud) signing with the Admin signing key
(see Roles); the keychain needs no distribution certificate. Check it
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
- Upload: the App Store Connect API build uploads
  (https://developer.apple.com/documentation/appstoreconnectapi/build-uploads): JWT ES256
  signed with the .p8 by openssl, audience appstoreconnect-v1, 15-minute tokens. Transporter
  for Linux was rejected: Apple ships it for RHEL only, its installer wants root (/usr/local/itms)
  and it bundles Java (Transporter User Guide). altool needs a Mac.
- Build numbers: `GET /v1/builds?filter[app]=` and `GET /v1/apps/{id}/buildUploads` (uploads
  still processing or failed also hold their number).
- Signing: `xcodebuild archive -allowProvisioningUpdates -authenticationKeyPath/-ID/-IssuerID`
  (`man xcodebuild`), export method `app-store-connect`.

Not verified against Apple yet (no API key exists): the upload and build-number calls (tested
against a fake server only), whether an upload without an asset-description file is enough for
every .ipa, the signing roles above. Open: simulator UI tests (need a runtime); release tags
beyond `testflight`.
