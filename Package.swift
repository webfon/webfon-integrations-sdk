// swift-tools-version:5.9
import PackageDescription

// At the repository's root, where Swift Package Manager looks for it.
let package = Package(
    name: "Webfon",
    platforms: [.iOS(.v15)],
    products: [.library(name: "Webfon", targets: ["Webfon"])],
    targets: [
        .target(name: "Webfon", path: "ios/Sources/Webfon", resources: [.copy("PrivacyInfo.xcprivacy"), .copy("ring.wav")]),
        .testTarget(name: "WebfonTests", dependencies: ["Webfon"], path: "ios/Tests/WebfonTests"),
    ]
)
