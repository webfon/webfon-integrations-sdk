// swift-tools-version:5.9
import PackageDescription

// The public mirror (webfon/webfon-integrations-sdk) keeps this file at its root and the package under ios/:
// its release workflow (.github/workflows/mobile.yml) sets this to "ios/".
let root = "ios/"

let package = Package(
    name: "Webfon",
    platforms: [.iOS(.v15)],
    products: [.library(name: "Webfon", targets: ["Webfon"])],
    targets: [
        .target(name: "Webfon", path: root + "Sources/Webfon", resources: [.copy("PrivacyInfo.xcprivacy"), .copy("ring.wav")]),
        .testTarget(name: "WebfonTests", dependencies: ["Webfon"], path: root + "Tests/WebfonTests"),
    ]
)
