import Combine
import Foundation
import NetworkExtension

@MainActor
final class SenderTunnel: ObservableObject {
    static let shared = SenderTunnel()
    private var providerID: String { (Bundle.main.bundleIdentifier ?? "app.sbridge.ios") + ".tunnel" }
    private var manager: NETunnelProviderManager?
    private var observer: AnyCancellable?
    private var pending: String?
    private var applying: String?
    private weak var relay: RelayController?
    @Published private var retry: Task<Void, Never>?
    private var repair = false
    private var stopping = false
    private var retries = 0
    private var connectedSince: Date?
    @Published private(set) var busy = false
    @Published private(set) var status: NEVPNStatus = .disconnected
    @Published private(set) var failed = false

    struct Offer: Decodable {
        let id: String
        let host: String
        let port: Int
        let cert: Data
        let token: Data
        let ipv6: Bool
    }

    var active: Bool { status != .disconnected && status != .invalid }
    var recovering: Bool { status == .reasserting && (busy || retry != nil) }

    private func load() async throws {
        let profiles = try await NETunnelProviderManager.loadAllFromPreferences()
        manager = profiles.first { ($0.protocolConfiguration as? NETunnelProviderProtocol)?.providerBundleIdentifier == providerID }
        observe()
    }

    func refresh(relay: RelayController) async {
        self.relay = relay
        if !busy { try? await load() }
        recover()
    }

    private func observe() {
        readStatus()
        observer = NotificationCenter.default.publisher(for: .NEVPNStatusDidChange, object: manager?.connection)
            .receive(on: RunLoop.main).sink { [weak self] _ in
                self?.readStatus()
            }
    }

    private func readStatus() {
        let previous = status
        status = manager?.connection.status ?? .disconnected
        if previous == .connecting && status == .disconnected { failed = true }
        if status == .connected {
            connectedSince = connectedSince ?? Date()
            failed = false
        } else {
            if let connectedSince, Date().timeIntervalSince(connectedSince) >= 30 { retries = 0 }
            connectedSince = nil
        }
        if status == .reasserting { recover(); return }
        retry?.cancel()
        retry = nil
        if repair { pending = nil; applying = nil; busy = false; repair = false }
        if !active { retries = 0; stopping = false }
    }

    func recover(resetAttempts: Bool = false) {
        guard !stopping, status == .reasserting, !busy, retry == nil else { return }
        if resetAttempts { retries = 0 }
        let delays = [1500, 4000, 10000]
        guard retries < delays.count, relay?.canRepairVPN == true else { return }
        let delay = delays[retries]
        retry = Task { [weak self] in
            do { try await Task.sleep(for: .milliseconds(delay)) } catch { return }
            guard let self else { return }
            self.retry = nil
            guard !self.stopping, self.status == .reasserting, !self.busy,
                  let relay = self.relay, relay.canRepairVPN else { return }
            self.retries += 1
            self.repair = true
            self.busy = true
            self.failed = false
            self.request(relay)
        }
    }

    private func request(_ relay: RelayController) {
        let id = UUID().uuidString
        pending = id
        relay.requestVPNShare(tunnelID: id)
        Task {
            try? await Task.sleep(for: .seconds(25))
            if pending == id { fail() }
        }
    }

    func connect(relay: RelayController) async {
        guard !busy && !active else { return }
        self.relay = relay
        stopping = false
        busy = true
        failed = false
        do {
            try await load()
            if active { busy = false; return }
            if manager?.isEnabled != true {
                let profile = manager ?? NETunnelProviderManager()
                let config = NETunnelProviderProtocol()
                config.providerBundleIdentifier = providerID
                config.serverAddress = "SBridge"
                config.disconnectOnSleep = false
                profile.protocolConfiguration = config
                profile.localizedDescription = "SBridge"
                profile.isEnabled = true
                try await profile.saveToPreferences()
                try await profile.loadFromPreferences()
                manager = profile
                observe()
            }
            guard busy, relay.senderStatus?.vpn_tunnel == true, relay.senderStatus?.vpn_allowed == true else {
                fail()
                return
            }
            request(relay)
        } catch { fail() }
    }

    func accept(_ offer: Offer) {
        guard offer.id == pending else { return }
        guard relay?.senderStatus?.vpn_allowed == true, relay?.senderStatus?.vpn_tunnel == true,
              LanAudio.isLocalAddress(offer.host), (1...65535).contains(offer.port),
              offer.token.count == 32, !offer.cert.isEmpty, offer.cert.count < 4096,
              let session = manager?.connection as? NETunnelProviderSession else { fail(); return }
        do {
            // Pass one-use credentials in memory, never in the saved profile.
            let options: [String: NSObject] = ["host": offer.host as NSString, "port": NSNumber(value: offer.port),
                "cert": offer.cert as NSData, "token": offer.token as NSData, "ipv6": NSNumber(value: offer.ipv6)]
            if repair {
                guard session.status == .reasserting, relay?.canRepairVPN == true, !stopping else { fail(); return }
                let data = try PropertyListSerialization.data(fromPropertyList: options, format: .binary, options: 0)
                let id = offer.id
                pending = nil
                applying = id
                try session.sendProviderMessage(data) { [weak self] response in
                    Task { @MainActor in
                        guard let self, self.applying == id else { return }
                        guard response == Data([1]) else { self.fail(); return }
                        self.applying = nil
                        self.busy = false
                        self.repair = false
                        self.readStatus()
                    }
                }
                Task {
                    try? await Task.sleep(for: .seconds(25))
                    if applying == id { fail() }
                }
                return
            }
            guard !stopping, !active else { fail(); return }
            try session.startTunnel(options: options)
            pending = nil
            busy = false
            status = session.status
        } catch { fail() }
    }

    func fail() {
        pending = nil
        applying = nil
        failed = true
        busy = false
        if repair { repair = false; recover() }
    }

    func linkLost() {
        if pending != nil || applying != nil { fail() }
    }

    func unavailable(_ id: String?) -> Bool {
        guard let id, pending == id else { return false }
        fail()
        return true
    }

    func stop() {
        stopping = true
        retry?.cancel()
        retry = nil
        repair = false
        retries = 0
        pending = nil
        applying = nil
        busy = false
        failed = false
        manager?.connection.stopVPNTunnel()
    }
}
