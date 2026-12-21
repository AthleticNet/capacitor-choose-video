// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "AthleticnetCapacitorChooseVideo",
    platforms: [.iOS(.v16)],
    products: [
        .library(
            name: "AthleticnetCapacitorChooseVideo",
            targets: ["CapacitorChooseVideoPlugin"])
    ],
    dependencies: [
        .package(url: "https://github.com/ionic-team/capacitor.git", from: "9.0.0")
    ],
    targets: [
        .target(
            name: "CapacitorChooseVideoPlugin",
            dependencies: [
                .product(name: "Capacitor", package: "capacitor")
            ],
            path: "ios/Sources/CapacitorChooseVideoPlugin"),
        .testTarget(
            name: "CapacitorChooseVideoPluginTests",
            dependencies: ["CapacitorChooseVideoPlugin"],
            path: "ios/Tests/CapacitorChooseVideoPluginTests")
    ]
)
