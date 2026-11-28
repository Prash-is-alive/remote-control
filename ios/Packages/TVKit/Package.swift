// swift-tools-version: 6.2
import PackageDescription

let strict: [SwiftSetting] = [
    .enableUpcomingFeature("NonisolatedNonsendingByDefault"),
    .enableUpcomingFeature("InferIsolatedConformances"),
]

let package = Package(
    name: "TVKit",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [
        // Networking and protocol for LG webOS TVs. No UI.
        .library(name: "TVKit", targets: ["TVKit"]),
        // An in-process fake TV (WebSocket server on 127.0.0.1) for tests and the app's demo mode.
        .library(name: "TVKitFake", targets: ["TVKitFake"]),
    ],
    targets: [
        .target(name: "TVKit", swiftSettings: strict),
        .target(name: "TVKitFake", dependencies: ["TVKit"], swiftSettings: strict),
        .testTarget(name: "TVKitTests", dependencies: ["TVKit", "TVKitFake"], swiftSettings: strict),
    ],
    swiftLanguageModes: [.v6]
)
