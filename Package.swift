// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "Reminder",
    // iOS 26 is the floor for the iOS app: AlarmKit *is* its critical tier.
    // The macOS app is unaffected; ReminderApp only builds for macOS.
    platforms: [.macOS(.v13), .iOS("26.0")],
    products: [
        .library(name: "ReminderCore", targets: ["ReminderCore"]),
        .library(name: "ReminderUI", targets: ["ReminderUI"]),
        .library(name: "ReminderAI", targets: ["ReminderAI"]),
        .library(name: "ReminderUpdate", targets: ["ReminderUpdate"]),
        .executable(name: "ReminderApp", targets: ["ReminderApp"]),
    ],
    targets: [
        .target(
            name: "ReminderCore",
            path: "Sources/ReminderCore"
        ),
        // SwiftUI pieces that are identical on the Mac and on iOS — the
        // priority colours, the help badge and its accessibility behaviour,
        // the wrapping link row, the interval picker — so the two apps cannot
        // drift on them and a fix lands on both at once.
        .target(
            name: "ReminderUI",
            dependencies: ["ReminderCore"],
            path: "Sources/ReminderUI"
        ),
        // The one place with a network path out of the app, kept out of
        // ReminderCore so Store.swift's "nothing leaves this machine"
        // invariant stays literally true and this boundary stays auditable.
        // Also holds the platform secret store, so Security.framework never
        // reaches the shared core.
        .target(
            name: "ReminderAI",
            dependencies: ["ReminderCore"],
            path: "Sources/ReminderAI"
        ),
        // The update check: reads the GitHub release feed and downloads the
        // newer build. The second route off the machine, kept apart for the
        // same reason as ReminderAI. Only the direct-download Mac build turns
        // it on; the App Store build updates through the store.
        .target(
            name: "ReminderUpdate",
            path: "Sources/ReminderUpdate"
        ),
        .executableTarget(
            name: "ReminderApp",
            dependencies: ["ReminderCore", "ReminderUI", "ReminderAI", "ReminderUpdate"],
            path: "Sources/ReminderApp",
            resources: [.process("Resources")]
        ),
        .testTarget(
            name: "ReminderCoreTests",
            dependencies: ["ReminderCore"],
            path: "Tests/ReminderCoreTests"
        ),
        // Tests that render the app's SwiftUI views and measure them: the
        // geometry tests run headless on every `swift test`; the pixel and
        // popover tests put windows on screen, so they run only with
        // PAUSELET_VISUAL_TESTS=1 (see scripts/visual_tests.sh).
        .testTarget(
            name: "ReminderAppTests",
            dependencies: ["ReminderApp", "ReminderCore", "ReminderAI", "ReminderUpdate"],
            path: "Tests/ReminderAppTests"
        ),
        .testTarget(
            name: "ReminderAITests",
            dependencies: ["ReminderAI"],
            path: "Tests/ReminderAITests"
        ),
        .testTarget(
            name: "ReminderUpdateTests",
            dependencies: ["ReminderUpdate"],
            path: "Tests/ReminderUpdateTests"
        ),
    ],
    // The code predates Swift 6 strict concurrency; keep the language mode it
    // was written for rather than churning the shipping macOS app.
    swiftLanguageModes: [.v5]
)
