// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "PingPort",
    platforms: [
        .macOS(.v15)
    ],
    products: [
        .library(name: "PingPortProtocol", targets: ["PingPortProtocol"]),
        .executable(name: "pingport", targets: ["pingport"])
    ],
    targets: [
        .target(
            name: "PingPortProtocol",
            path: "Sources/PingPortProtocol"
        ),
        .executableTarget(
            name: "pingport",
            dependencies: ["PingPortProtocol"],
            path: "Sources/pingport",
            linkerSettings: [
                .linkedFramework("AppKit"),
                .linkedFramework("CoreImage"),
                .linkedFramework("Network"),
                .linkedFramework("Security"),
                .linkedFramework("UserNotifications")
            ]
        ),
        .testTarget(
            name: "PingPortProtocolTests",
            dependencies: ["PingPortProtocol"],
            path: "Tests/PingPortProtocolTests"
        )
    ]
)
