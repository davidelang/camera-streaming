// swift-tools-version:6.0
// App logic, ported from the Android app's non-UI code. Pure Swift (Foundation is fine;
// no UIKit, SwiftUI, SwiftData): build_app builds and tests it on Linux. Add more targets here
// (or more Packages/<Name>/) as the Android modules suggest.
import PackageDescription

let package = Package(
  name: "__CORE__",
  platforms: [.iOS(.v17), .macOS(.v14)],
  products: [.library(name: "__CORE__", targets: ["__CORE__"])],
  targets: [
    .target(name: "__CORE__"),
    .testTarget(name: "__CORE__Tests", dependencies: ["__CORE__"]),
  ]
)
