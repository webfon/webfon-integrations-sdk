// swift-tools-version: 5.9
import PackageDescription

// React Native's Swift Package Manager setup (0.88 on). An app reaches this folder through
// ios/build/generated/autolinking/libs/WebfonReactNative (package.json's swiftpmConfig), where the paths to React Native's own
// packages start. Two targets, as one cannot hold Swift and Objective-C++.
let package = Package(
    name: "WebfonReactNative",
    platforms: [.iOS("15.1")],
    products: [.library(name: "WebfonReactNative", targets: ["WebfonReactNative"])],
    dependencies: [
        .package(name: "ReactNative", path: "../../../../xcframeworks"),
        .package(name: "React-GeneratedCode", path: "../../../ios"),
    ],
    targets: [
        .target(
            name: "WebfonSDK",
            path: ".",
            exclude: ["bridge"],
            resources: [.copy("sdk/PrivacyInfo.xcprivacy"), .copy("sdk/ring.wav")]
        ),
        .target(
            name: "WebfonReactNative",
            dependencies: [
                "WebfonSDK",
                .product(name: "ReactHeaders", package: "ReactNative"),
                .product(name: "ReactNativeHeaders", package: "ReactNative"),
                .product(name: "ReactNativeDependenciesHeaders", package: "ReactNative"),
                .product(name: "ReactAppHeaders", package: "React-GeneratedCode"),
            ],
            path: "bridge",
            publicHeadersPath: ".",   // none, but it must name a folder
            // As React Native's own builds: its C++ classes differ between the two.
            cxxSettings: [.define("DEBUG", .when(configuration: .debug)), .define("NDEBUG", .when(configuration: .release))]
        ),
    ],
    cxxLanguageStandard: .cxx20
)
