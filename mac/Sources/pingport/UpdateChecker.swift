import AppKit
import CryptoKit
import Foundation

struct AvailableUpdate: Sendable, Equatable {
    let version: String
    let releasePageUrl: URL
    let dmgUrl: URL?
    let sha256Url: URL?
}

/// Event-driven GitHub Releases updater (zero polling timers, max once per 6 hours automatically).
/// Verifies SHA-256 checksum before installing the downloaded PingPort-macOS-arm64.dmg.
enum UpdateChecker {
    static let currentVersion = "1.4.0"
    static let repositoryUrl = URL(string: "https://github.com/shovon05/pingport")!
    private static let latestReleaseApiUrl = URL(string: "https://api.github.com/repos/shovon05/pingport/releases/latest")!
    private static let minimumAutoCheckInterval: TimeInterval = 6 * 60 * 60
    private static let dmgAssetName = "PingPort-macOS-arm64.dmg"
    private static let shaAssetName = "PingPort-macOS-arm64.dmg.sha256"

    private final class CheckClock: @unchecked Sendable {
        private let lock = NSLock()
        private var lastCheck: Date?

        func shouldAutoCheck() -> Bool {
            lock.lock()
            defer { lock.unlock() }
            if let lastCheck, Date().timeIntervalSince(lastCheck) < UpdateChecker.minimumAutoCheckInterval {
                return false
            }
            lastCheck = Date()
            return true
        }

        func markChecked() {
            lock.lock()
            defer { lock.unlock() }
            lastCheck = Date()
        }
    }

    private static let clock = CheckClock()

    static func checkForUpdates(
        force: Bool = false,
        completion: @escaping @Sendable (Result<AvailableUpdate?, Error>) -> Void
    ) {
        if !force && !clock.shouldAutoCheck() {
            return
        }
        clock.markChecked()

        var request = URLRequest(url: latestReleaseApiUrl, timeoutInterval: 6)
        request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        request.setValue("PingPort/\(currentVersion)", forHTTPHeaderField: "User-Agent")

        URLSession.shared.dataTask(with: request) { data, response, error in
            if let error {
                completion(.failure(error))
                return
            }
            guard let http = response as? HTTPURLResponse, http.statusCode == 200, let data else {
                completion(.success(nil))
                return
            }
            do {
                guard let json = try JSONSerialization.jsonObject(with: data) as? [String: Any],
                      let rawTag = json["tag_name"] as? String,
                      let htmlUrlText = json["html_url"] as? String,
                      let htmlUrl = URL(string: htmlUrlText),
                      htmlUrl.scheme == "https" else {
                    completion(.success(nil))
                    return
                }
                let latestVersion = rawTag.hasPrefix("v") ? String(rawTag.dropFirst()) : rawTag
                guard isVersionNewer(latestVersion, than: currentVersion) else {
                    completion(.success(nil))
                    return
                }

                var dmgUrl: URL?
                var shaUrl: URL?
                if let assets = json["assets"] as? [[String: Any]] {
                    for asset in assets {
                        guard let name = asset["name"] as? String,
                              let downloadText = asset["browser_download_url"] as? String,
                              let downloadUrl = URL(string: downloadText),
                              downloadUrl.scheme == "https" else {
                            continue
                        }
                        if name == dmgAssetName { dmgUrl = downloadUrl }
                        if name == shaAssetName { shaUrl = downloadUrl }
                    }
                }
                completion(.success(AvailableUpdate(
                    version: latestVersion,
                    releasePageUrl: htmlUrl,
                    dmgUrl: dmgUrl,
                    sha256Url: shaUrl
                )))
            } catch {
                completion(.failure(error))
            }
        }.resume()
    }

    static func downloadAndInstall(
        _ update: AvailableUpdate,
        progress: @escaping @Sendable (String) -> Void,
        completion: @escaping @Sendable (Result<Void, Error>) -> Void
    ) {
        guard let dmgUrl = update.dmgUrl, let shaUrl = update.sha256Url else {
            NSWorkspace.shared.open(update.releasePageUrl)
            completion(.success(()))
            return
        }

        progress("Downloading PingPort \(update.version)…")
        DispatchQueue.global(qos: .userInitiated).async {
            let tempDir = FileManager.default.temporaryDirectory
                .appendingPathComponent("pingport-update-\(UUID().uuidString)", isDirectory: true)
            let mountDir = tempDir.appendingPathComponent("mnt", isDirectory: true)
            defer {
                _ = run("/usr/bin/hdiutil", ["detach", mountDir.path, "-quiet", "-force"])
                try? FileManager.default.removeItem(at: tempDir)
            }

            do {
                try FileManager.default.createDirectory(at: mountDir, withIntermediateDirectories: true)
                let shaData = try fetchHttpsData(from: shaUrl)
                let dmgData = try fetchHttpsData(from: dmgUrl)

                let expectedHash = String(decoding: shaData, as: UTF8.self)
                    .split(whereSeparator: { $0.isWhitespace })
                    .first
                    .map { String($0).lowercased() } ?? ""
                let actualHash = SHA256.hash(data: dmgData)
                    .map { String(format: "%02x", $0) }
                    .joined()

                guard expectedHash.count == 64,
                      expectedHash.allSatisfy({ $0.isHexDigit }),
                      expectedHash == actualHash else {
                    throw NSError(
                        domain: "com.shovon05.pingport.update",
                        code: 1,
                        userInfo: [NSLocalizedDescriptionKey: "SHA-256 verification failed; update cancelled."]
                    )
                }

                let dmgFile = tempDir.appendingPathComponent(dmgAssetName)
                try dmgData.write(to: dmgFile, options: [.atomic])

                progress("Installing PingPort \(update.version)…")
                guard run("/usr/bin/hdiutil", ["attach", dmgFile.path, "-nobrowse", "-readonly", "-mountpoint", mountDir.path, "-quiet"]) == 0 else {
                    throw NSError(
                        domain: "com.shovon05.pingport.update",
                        code: 2,
                        userInfo: [NSLocalizedDescriptionKey: "Could not mount downloaded DMG."]
                    )
                }

                let sourceApp = mountDir.appendingPathComponent("PingPort.app")
                let targetApp: URL = {
                    let bundleUrl = Bundle.main.bundleURL.standardizedFileURL
                    if bundleUrl.lastPathComponent == "PingPort.app" && !bundleUrl.path.hasPrefix("/Volumes/") {
                        return bundleUrl
                    }
                    return URL(fileURLWithPath: "/Applications/PingPort.app")
                }()
                guard FileManager.default.fileExists(atPath: sourceApp.path) else {
                    throw NSError(
                        domain: "com.shovon05.pingport.update",
                        code: 3,
                        userInfo: [NSLocalizedDescriptionKey: "PingPort.app not found inside DMG."]
                    )
                }

                let parentDir = targetApp.deletingLastPathComponent()
                let stagingApp = parentDir.appendingPathComponent(".PingPort-update.app", isDirectory: true)
                try? FileManager.default.removeItem(at: stagingApp)
                guard run("/usr/bin/ditto", [sourceApp.path, stagingApp.path]) == 0 else {
                    NSWorkspace.shared.open(update.releasePageUrl)
                    throw NSError(
                        domain: "com.shovon05.pingport.update",
                        code: 4,
                        userInfo: [NSLocalizedDescriptionKey: "Write access to \(parentDir.path) denied; opened release page."]
                    )
                }

                if FileManager.default.fileExists(atPath: targetApp.path) {
                    _ = try FileManager.default.replaceItemAt(targetApp, withItemAt: stagingApp)
                } else {
                    try FileManager.default.moveItem(at: stagingApp, to: targetApp)
                }
                _ = run("/usr/bin/xattr", ["-cr", targetApp.path])

                AgentPaths.appendLog("updated to PingPort \(update.version) (SHA-256 verified)")
                completion(.success(()))

                // Relaunch the newly installed bundle cleanly after a short handoff.
                let relaunch = Process()
                relaunch.executableURL = URL(fileURLWithPath: "/bin/sh")
                relaunch.arguments = ["-c", "sleep 0.8 && open -n \"$1\"", "_", targetApp.path]
                try? relaunch.run()
                DispatchQueue.main.async {
                    NSApplication.shared.terminate(nil)
                }
            } catch {
                completion(.failure(error))
            }
        }
    }

    static func isVersionNewer(_ candidate: String, than current: String) -> Bool {
        let a = candidate.split(separator: ".").map { Int($0) ?? 0 }
        let b = current.split(separator: ".").map { Int($0) ?? 0 }
        let count = max(a.count, b.count)
        for index in 0..<count {
            let av = index < a.count ? a[index] : 0
            let bv = index < b.count ? b[index] : 0
            if av != bv { return av > bv }
        }
        return false
    }

    private final class DownloadBox: @unchecked Sendable {
        private let lock = NSLock()
        private var data: Data?
        private var error: Error?

        func setData(_ value: Data) {
            lock.lock()
            data = value
            lock.unlock()
        }

        func setError(_ value: Error) {
            lock.lock()
            error = value
            lock.unlock()
        }

        func result() -> (Data?, Error?) {
            lock.lock()
            defer { lock.unlock() }
            return (data, error)
        }
    }

    private static func isAllowedDownloadHost(_ url: URL?) -> Bool {
        guard let url, url.scheme == "https", let host = url.host?.lowercased() else {
            return false
        }
        return host == "github.com" || host.hasSuffix(".githubusercontent.com")
    }

    private static func fetchHttpsData(from url: URL) throws -> Data {
        guard isAllowedDownloadHost(url) else {
            throw NSError(
                domain: "com.shovon05.pingport.update",
                code: 5,
                userInfo: [NSLocalizedDescriptionKey: "Unexpected download host."]
            )
        }
        let box = DownloadBox()
        let sem = DispatchSemaphore(value: 0)
        var req = URLRequest(url: url, timeoutInterval: 30)
        req.setValue("PingPort/\(currentVersion)", forHTTPHeaderField: "User-Agent")
        URLSession.shared.dataTask(with: req) { data, response, error in
            defer { sem.signal() }
            if let error {
                box.setError(error)
                return
            }
            guard let http = response as? HTTPURLResponse,
                  http.statusCode == 200,
                  isAllowedDownloadHost(http.url),
                  let data,
                  data.count <= 64 * 1024 * 1024 else {
                box.setError(NSError(
                    domain: "com.shovon05.pingport.update",
                    code: 6,
                    userInfo: [NSLocalizedDescriptionKey: "Download failed."]
                ))
                return
            }
            box.setData(data)
        }.resume()
        _ = sem.wait(timeout: .now() + 35)
        let (dataResult, errorResult) = box.result()
        if let errorResult { throw errorResult }
        guard let dataResult else {
            throw NSError(
                domain: "com.shovon05.pingport.update",
                code: 7,
                userInfo: [NSLocalizedDescriptionKey: "Download timed out."]
            )
        }
        return dataResult
    }

    private static func run(_ executable: String, _ arguments: [String]) -> Int32 {
        let process = Process()
        process.executableURL = URL(fileURLWithPath: executable)
        process.arguments = arguments
        process.standardOutput = FileHandle.nullDevice
        process.standardError = FileHandle.nullDevice
        do {
            try process.run()
            process.waitUntilExit()
            return process.terminationStatus
        } catch {
            return -1
        }
    }
}
