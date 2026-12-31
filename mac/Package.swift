// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "MacDroidSync",
    platforms: [
        .macOS(.v15)
    ],
    products: [
        .library(name: "DndSyncProtocol", targets: ["DndSyncProtocol"]),
        .executable(name: "dndsync", targets: ["dndsync"])
    ],
    targets: [
        .target(
            name: "DndSyncProtocol",
            path: "Sources/DndSyncProtocol"
        ),
        .executableTarget(
            name: "dndsync",
            dependencies: ["DndSyncProtocol"],
            path: "Sources/dndsync",
            linkerSettings: [
                .linkedFramework("AppKit"),
                .linkedFramework("CoreImage"),
                .linkedFramework("Network"),
                .linkedFramework("Security")
            ]
        ),
        .testTarget(
            name: "DndSyncProtocolTests",
            dependencies: ["DndSyncProtocol"],
            path: "Tests/DndSyncProtocolTests"
        )
    ]
)
