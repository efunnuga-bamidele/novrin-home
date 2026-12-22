// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "novrin-home",
    platforms: [.macOS(.v14)],
    dependencies: [.package(path: "../../novrin-kit")],
    targets: [
        .target(name: "HomeCore", dependencies: [.product(name: "NovrinKit", package: "novrin-kit")]),
        .executableTarget(name: "NovrinHome", dependencies: [
            "HomeCore", .product(name: "NovrinKit", package: "novrin-kit"), .product(name: "NovrinUI", package: "novrin-kit"),
        ]),
        .testTarget(name: "HomeCoreTests", dependencies: ["HomeCore"]),
    ],
    swiftLanguageModes: [.v6]
)
