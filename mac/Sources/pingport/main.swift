import Foundation
import PingPortProtocol

// A peer that disconnects early must not kill the process. SO_NOSIGPIPE is not enough:
// setsockopt fails if the peer has already closed.
signal(SIGPIPE, SIG_IGN)

let arguments = Array(CommandLine.arguments.dropFirst())
let isRunningInsideAppBundle = (Bundle.main.bundleIdentifier != nil)
let defaultCommand = isRunningInsideAppBundle ? "open" : "status"
let command = arguments.first ?? defaultCommand

func requireRunningAgentResponse(_ controlCommand: String) -> String {
    guard let response = UnixControlSocketClient.send(command: controlCommand) else {
        fputs("pingport agent is not running or not responding. Open PingPort.app or run: pingport install\n", stderr)
        exit(1)
    }
    return response
}

switch command {
case "open":
    // If the background agent is already running, simply surface its window (single-instance).
    if UnixControlSocketClient.send(command: "open") != nil {
        exit(0)
    }
    do {
        let agent = SyncAgent()
        try agent.runForever(openWindowOnStart: true)
    } catch {
        AgentPaths.appendLog("fatal: \(error.localizedDescription)")
        fputs("fatal: \(error.localizedDescription)\n", stderr)
        exit(1)
    }

case "run":
    do {
        let agent = SyncAgent()
        try agent.runForever(openWindowOnStart: false)
    } catch {
        AgentPaths.appendLog("fatal: \(error.localizedDescription)")
        fputs("fatal: \(error.localizedDescription)\n", stderr)
        exit(1)
    }

case "install":
    do {
        try LaunchAgentInstaller.install()
        print("Installed and loaded \(AgentPaths.launchAgentLabel)")
    } catch {
        fputs("install failed: \(error.localizedDescription)\n", stderr)
        exit(1)
    }

case "uninstall":
    LaunchAgentInstaller.uninstall()
    print("Uninstalled \(AgentPaths.launchAgentLabel)")

case "pair":
    let response = requireRunningAgentResponse("pair")
    if response.hasPrefix("pair:") {
        let pairingText = String(response.dropFirst("pair:".count))
        if let qr = TerminalQrCode.render(text: pairingText) {
            print(qr)
            print("")
        }
        print("Pairing code (valid for 2 minutes):")
        print(pairingText)
    } else {
        fputs("\(response)\n", stderr)
        exit(1)
    }

case "unpair":
    print(requireRunningAgentResponse("unpair"))

case "status":
    if let response = UnixControlSocketClient.send(command: "status") {
        print(response)
    } else {
        let store = AgentStateStore().snapshot()
        print("Agent: not running")
        print("Device name: \(store.effectiveDeviceName)")
        print("Paired: \(KeychainSecretStore.loadSecret() != nil ? "yes" : "no")")
        print("Paused: \(store.isPaused ? "yes" : "no")")
        print("Last known DND: \(store.isDndOn ? "on" : "off") (v\(store.stateVersion))")
        print("Note: macOS has no public API to read current Focus state; value above is last known on disk.")
    }

case "report":
    guard arguments.count == 2, (arguments[1] == "on" || arguments[1] == "off") else {
        fputs("Usage: pingport report on|off\n", stderr)
        exit(1)
    }
    let reportCommand = "report \(arguments[1])"
    if let response = UnixControlSocketClient.send(command: reportCommand) {
        print(response)
        break
    }
    do {
        try AgentPaths.ensurePrivateDirectories()
        try Data(arguments[1].utf8).write(to: AgentPaths.pendingReportUrl, options: [.atomic])
    } catch {
        fputs("pingport agent is not responding and the report could not be saved\n", stderr)
        exit(1)
    }
    // The agent may have started between the failed send and the write.
    if let response = UnixControlSocketClient.send(command: reportCommand) {
        try? FileManager.default.removeItem(at: AgentPaths.pendingReportUrl)
        print(response)
    } else {
        print("pingport agent is not responding; report saved and will sync when it starts")
    }

case "pause":
    print(requireRunningAgentResponse("pause"))

case "resume":
    print(requireRunningAgentResponse("resume"))

case "menubar":
    guard arguments.count == 2, (arguments[1] == "on" || arguments[1] == "off") else {
        fputs("Usage: pingport menubar on|off\n", stderr)
        exit(1)
    }
    print(requireRunningAgentResponse("menubar \(arguments[1])"))

case "logs":
    if let content = try? String(contentsOf: AgentPaths.logFileUrl, encoding: .utf8) {
        print(content, terminator: "")
    } else {
        print("No logs yet at \(AgentPaths.logFileUrl.path)")
    }

default:
    print("""
    Usage: pingport <command>
      open            Open the PingPort setup & pairing window
      install         Install and start the LaunchAgent
      uninstall       Stop and remove the LaunchAgent
      pair            Show a QR code and open a 2-minute pairing window
      unpair          Wipe pairing secret and peer state
      status          Show pairing and last known DND status
      report on|off   Report a local Focus change from Shortcuts automation
      pause           Pause syncing
      resume          Resume syncing and exchange state
      menubar on|off  Toggle menu bar status item (default: on)
      logs            Print agent logs
    """)
}
