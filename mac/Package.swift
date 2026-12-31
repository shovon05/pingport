// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "AMS",
    platforms: [
        .macOS(.v15)
    ],
    products: [
        .library(name: "AMSProtocol", targets: ["AMSProtocol"]),
        .executable(name: "ams", targets: ["ams"])
    ],
    targets: [
        .target(
            name: "AMSProtocol",
            path: "Sources/AMSProtocol"
        ),
        .executableTarget(
            name: "ams",
            dependencies: ["AMSProtocol"],
            path: "Sources/ams",
            linkerSettings: [
                .linkedFramework("AppKit"),
                .linkedFramework("CoreImage"),
                .linkedFramework("Network"),
                .linkedFramework("Security"),
                .linkedFramework("UserNotifications")
            ]
        ),
        .testTarget(
            name: "AMSProtocolTests",
            dependencies: ["AMSProtocol"],
            path: "Tests/AMSProtocolTests"
        )
    ]
)
