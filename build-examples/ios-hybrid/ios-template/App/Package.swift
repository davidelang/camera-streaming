// swift-tools-version:6.0
// The SwiftUI layer: views and Apple-only glue. Compiled on the Mac (build_app --mac-build,
// --archive) and, with the Darwin SDK, on Linux (build_app --ui). Keep logic in
// Packages/__CORE__, which builds and tests on Linux.
import PackageDescription

let package = Package(
  name: "__UI__",
  platforms: [.iOS(.v17)],
  products: [.library(name: "__UI__", targets: ["__UI__"])],
  dependencies: [.package(path: "../Packages/__CORE__")],
  targets: [
    .target(
      name: "__UI__",
      dependencies: [.product(name: "__CORE__", package: "__CORE__")]
    )
  ]
)
