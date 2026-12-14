require "json"

package = JSON.parse(File.read(File.join(__dir__, "package.json")))

# React Native's CocoaPods setup reads it in node_modules; ios/Package.swift is Swift Package Manager's.
Pod::Spec.new do |s|
  s.name = "WebfonReactNative"
  s.version = package["version"]
  s.summary = package["description"]
  s.homepage = package["homepage"]
  s.license = package["license"]
  s.author = package["author"]
  s.platforms = { :ios => min_ios_version_supported }
  s.source = { :git => "https://github.com/webfon/webfon-mobile-sdk.git", :tag => s.version.to_s }
  s.swift_version = "5.0"
  s.source_files = "ios/WebfonBridge.swift", "ios/sdk/*.swift", "ios/bridge/*.mm"
  s.resource_bundles = { "WebfonReactNative" => ["ios/sdk/ring.wav", "ios/sdk/PrivacyInfo.xcprivacy"] }
  install_modules_dependencies(s)
end
