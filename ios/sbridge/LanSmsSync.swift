import CryptoKit
import Darwin
import Foundation
import Network
import OSLog

@MainActor
final class LanSmsSync {
    struct Endpoint: Decodable {
        let host: String
        let port: UInt16
    }

    private final class Peer {
        let connection: NWConnection
        var link: SecureLink

        init(_ connection: NWConnection, link: SecureLink) {
            self.connection = connection
            self.link = link
        }
    }

    private let monitors = [NWPathMonitor(), NWPathMonitor(requiredInterfaceType: .wifi),
                            NWPathMonitor(requiredInterfaceType: .other)]
    private var pendingPaths = 0
    private var tried = Set<String>()
    private var peers: [Peer] = []
    private var active: Peer?
    private var closed = false
    private let onFrame: (Data) -> Void
    private let onFailure: () -> Void

    init(endpoints: [Endpoint], link: SecureLink, onFrame: @escaping (Data) -> Void, onFailure: @escaping () -> Void) {
        self.onFrame = onFrame
        self.onFailure = onFailure
        pendingPaths = monitors.count
        for monitor in monitors {
            monitor.pathUpdateHandler = { [weak self, weak monitor] path in
                DispatchQueue.main.async {
                    guard let self, let monitor, monitor.pathUpdateHandler != nil, !self.closed else { return }
                    monitor.pathUpdateHandler = nil
                    monitor.cancel()
                    self.pendingPaths -= 1
                    self.open(endpoints, on: path, using: link)
                }
            }
            monitor.start(queue: .main)
        }
    }

    func close() {
        closed = true
        monitors.forEach { $0.cancel() }
        peers.forEach { $0.connection.cancel() }
        peers.removeAll()
        active = nil
    }

    private func open(_ endpoints: [Endpoint], on path: NWPath, using link: SecureLink) {
        guard active == nil else { return }
        for endpoint in endpoints {
            guard LanAudio.isLocalAddress(endpoint.host), let address = IPv4Address(endpoint.host),
                  endpoint.port >= 1024, let port = NWEndpoint.Port(rawValue: endpoint.port) else { continue }
            // A Personal Hotspot host can expose its LAN as a bridge. Bind to the actual
            // on-link interface so a cellular or VPN route to the same private IP cannot win.
            for interface in path.availableInterfaces where interface.type == .wifi || interface.name.hasPrefix("bridge") {
                guard Self.isOnLink(address, interface: interface.name),
                      tried.insert("\(endpoint.host):\(endpoint.port)%\(interface.name)").inserted else { continue }
                let parameters = NWParameters.tcp
                parameters.requiredInterface = interface
                let connection = NWConnection(host: .ipv4(address), port: port, using: parameters)
                let peer = Peer(connection, link: link)
                peers.append(peer)
                connection.stateUpdateHandler = { [weak self, weak peer] state in
                    DispatchQueue.main.async {
                        guard let self, let peer, self.peers.contains(where: { $0 === peer }) else { return }
                        switch state {
                        case .ready: self.authenticate(peer)
                        case .waiting, .failed, .cancelled: self.fail(peer)
                        default: break
                        }
                    }
                }
                connection.start(queue: .main)
            }
        }
        if peers.isEmpty && pendingPaths == 0 { onFailure() }
    }

    private static func isOnLink(_ address: IPv4Address, interface: String) -> Bool {
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0, let list else { return false }
        defer { freeifaddrs(list) }
        let remote = address.rawValue.withUnsafeBytes { $0.loadUnaligned(as: UInt32.self) }
        var entry: UnsafeMutablePointer<ifaddrs>? = list
        while let current = entry {
            let item = current.pointee
            entry = item.ifa_next
            guard String(cString: item.ifa_name) == interface,
                  let local = item.ifa_addr, local.pointee.sa_family == UInt8(AF_INET),
                  let netmask = item.ifa_netmask else { continue }
            let localIP = UnsafeRawPointer(local).load(as: sockaddr_in.self).sin_addr.s_addr
            let mask = UnsafeRawPointer(netmask).load(as: sockaddr_in.self).sin_addr.s_addr
            if mask != 0, localIP != remote, localIP & mask == remote & mask { return true }
        }
        return false
    }

    private func authenticate(_ peer: Peer) {
        // All candidate sockets carry the same sealed empty proof. The sender serves one.
        guard let proof = try? RelayWire.frame(peer.link.seal(Data())) else { return fail(peer) }
        peer.connection.send(content: proof, completion: .contentProcessed { [weak self, weak peer] error in
            DispatchQueue.main.async {
                guard let self, let peer, self.peers.contains(where: { $0 === peer }) else { return }
                if error == nil { self.receiveLength(peer) } else { self.fail(peer) }
            }
        })
    }

    private func receiveLength(_ peer: Peer) {
        receive(4, from: peer) { [weak self, weak peer] data in
            guard let self, let peer else { return }
            let size = data.reduce(0) { ($0 << 8) | Int($1) }
            guard (25...RelayWire.limit).contains(size) else { return self.fail(peer) }
            self.receive(size, from: peer) { [weak self, weak peer] packet in
                guard let self, let peer else { return }
                guard let payload = try? peer.link.open(packet) else { return self.fail(peer) }
                if self.active == nil {
                    self.active = peer
                    for other in self.peers where other !== peer { other.connection.cancel() }
                    self.peers = [peer]
                }
                self.onFrame(payload)
                if !self.closed { self.receiveLength(peer) }
            }
        }
    }

    private func receive(_ size: Int, from peer: Peer, deliver: @escaping @MainActor (Data) -> Void) {
        peer.connection.receive(minimumIncompleteLength: size, maximumLength: size) {
            [weak self, weak peer] data, _, _, error in
            DispatchQueue.main.async {
                guard let self, let peer, self.peers.contains(where: { $0 === peer }) else { return }
                if error == nil, let data, data.count == size { deliver(data) } else { self.fail(peer) }
            }
        }
    }

    private func fail(_ peer: Peer) {
        peers.removeAll { $0 === peer }
        peer.connection.cancel()
        if active === peer || peers.isEmpty && pendingPaths == 0 { onFailure() }
    }
}

/// LAN Wi-Fi control transport: the same sealed JSON control protocol as BLE, carried
/// over one TCP connection to the paired Android's `_sbridge._tcp` Bonjour service.
///
/// This object owns browsing, the TCP connection, its own `SecureLink` session and
/// heartbeat. It knows nothing about call/SMS state: authenticated payloads are handed
/// to `onPayload` and the controller decides whether this transport is the active one
/// or a muted standby. Sealed frames are always opened here, even while muted, so the
/// link counters stay in step; frames are never replayed onto another transport.
///
/// Handshake mirrors BLE: receiver hello with secret/next tags, Android's 98-byte
/// hello verified with the secret then the next key, then a sealed explicit-capability
/// `ready` (never the compact `rc=1` form, never `rekey`: a LAN session must not rotate
/// or persist pairing keys). Android answers with a sealed `{"type":"ready"}`.
@MainActor
final class LanControl {
    static let serviceType = "_sbridge._tcp"

    var onAuthenticated: (@MainActor () -> Void)?
    var onPayload: (@MainActor (Data) -> Void)?
    var onClose: (@MainActor () -> Void)?
    /// Android ended the promotion grace early; intercepted like heartbeats so
    /// it is delivered while this session is still a muted standby.
    var onPromote: (@MainActor () -> Void)?
    private(set) var isAuthenticated = false

    private enum Phase { case idle, connecting, serverHello, ready, authenticated }
    private struct Header: Decodable {
        let type: String
        let id: String?
    }

    private let keys: @MainActor () -> [Data]
    private let readyFields: @MainActor () -> [String: String]
    private let logger = Logger(subsystem: "app.sbridge.ios", category: "LAN control")

    private var browser: NWBrowser?
    private var connection: NWConnection?
    private var link: SecureLink?
    private var clientKey: P256.KeyAgreement.PrivateKey?
    private var phase = Phase.idle
    private var candidates: [NWEndpoint] = []
    private var lastFailedKey: String?
    private var connectionGeneration = 0
    private var closed = true
    private var backoff = Duration.seconds(1)
    private var retryTask: Task<Void, Never>?
    private var heartbeatTask: Task<Void, Never>?
    private var handshakeTask: Task<Void, Never>?
    private var lastReceivedAt = ContinuousClock.now

    init(keys: @escaping @MainActor () -> [Data],
         readyFields: @escaping @MainActor () -> [String: String]) {
        self.keys = keys
        self.readyFields = readyFields
    }

    func start() {
        guard closed else { return }
        closed = false
        backoff = .seconds(1)
        startBrowser()
        attemptConnect()
    }

    /// Idempotent. Does not call `onClose`: the controller asked for this teardown.
    func close() {
        guard !closed else { return }
        closed = true
        connectionGeneration += 1
        retryTask?.cancel()
        retryTask = nil
        teardownConnection()
        teardownBrowser()
        candidates.removeAll()
        lastFailedKey = nil
        onAuthenticated = nil
        onPayload = nil
        onClose = nil
        onPromote = nil
    }

    /// A network change or the app becoming active is a reason to retry promptly
    /// instead of waiting out the backoff, or to prove a live session still answers.
    func nudge() {
        guard !closed else { return }
        backoff = .seconds(1)
        retryTask?.cancel()
        retryTask = nil
        if isAuthenticated {
            // Prove the session still answers, but never reset the heartbeat
            // clock: foregrounding/network nudges would otherwise mask a
            // half-open socket for another 45 s each time. Cap the last-heard
            // time at 30 s ago so a missing pong fails the session within
            // one heartbeat tick, while a live pong refreshes it at once.
            lastReceivedAt = min(lastReceivedAt, ContinuousClock.now.advanced(by: .seconds(-30)))
            sendHeartbeat(generation: connectionGeneration)
        } else if connection == nil {
            teardownBrowser()
            candidates.removeAll()
            startBrowser()
            attemptConnect()
        }
    }

    /// Seals and queues one JSON payload on this transport's own link.
    @discardableResult
    func send(_ payload: Data) -> Bool {
        guard isAuthenticated, phase == .authenticated else { return false }
        return sendSealed(payload, generation: connectionGeneration)
    }

    /// Drops the current connection (protocol error or a failed send) and reconnects
    /// with backoff. `onClose` fires only if an authenticated session was lost.
    func dropConnection() {
        guard !closed, connection != nil else { return }
        failConnection(generation: connectionGeneration)
    }

    // MARK: Browsing

    private func startBrowser() {
        guard !closed, browser == nil else { return }
        let parameters = NWParameters.tcp
        parameters.includePeerToPeer = true
        let browser = NWBrowser(for: .bonjourWithTXTRecord(type: Self.serviceType, domain: nil),
                                using: parameters)
        self.browser = browser
        browser.stateUpdateHandler = { [weak self, weak browser] state in
            DispatchQueue.main.async {
                guard let self, let browser, self.browser === browser, !self.closed else { return }
                switch state {
                case .failed:
                    self.teardownBrowser()
                    self.scheduleRetry()
                case .waiting:
                    // Local-network permission or no usable interface yet. The browser
                    // recovers on its own; a later nudge restarts it if it does not.
                    self.logger.info("LAN control browsing is waiting")
                default:
                    break
                }
            }
        }
        browser.browseResultsChangedHandler = { [weak self, weak browser] results, _ in
            DispatchQueue.main.async {
                guard let self, let browser, self.browser === browser, !self.closed else { return }
                self.candidates = results.compactMap { result in
                    guard case .bonjour(let txt) = result.metadata, txt.dictionary["v"] == "1" else {
                        return nil
                    }
                    return result.endpoint
                }
                if self.connection == nil && self.retryTask == nil { self.attemptConnect() }
            }
        }
        browser.start(queue: .main)
    }

    private func teardownBrowser() {
        guard let browser else { return }
        browser.stateUpdateHandler = nil
        browser.browseResultsChangedHandler = nil
        browser.cancel()
        self.browser = nil
    }

    // MARK: Connection

    private func attemptConnect() {
        guard !closed, connection == nil else { return }
        // Prefer a candidate that did not just fail, so a second advertiser (or a
        // stale record for the same phone) cannot starve the real one.
        let endpoint = candidates.first { String(describing: $0) != lastFailedKey } ?? candidates.first
        guard let endpoint else { return }
        connectionGeneration += 1
        let generation = connectionGeneration
        phase = .connecting
        isAuthenticated = false
        link = nil
        clientKey = nil
        let tcp = NWProtocolTCP.Options()
        tcp.enableKeepalive = true
        tcp.keepaliveIdle = 15
        tcp.connectionTimeout = 10
        let parameters = NWParameters(tls: nil, tcp: tcp)
        parameters.includePeerToPeer = true
        // Connect to the browsed service endpoint itself; never extract an IP from it.
        let connection = NWConnection(to: endpoint, using: parameters)
        self.connection = connection
        connection.stateUpdateHandler = { [weak self, weak connection] state in
            DispatchQueue.main.async {
                guard let self, let connection, self.connection === connection,
                      self.connectionGeneration == generation, !self.closed else { return }
                switch state {
                case .ready:
                    self.beginHandshake(generation: generation)
                case .waiting, .failed, .cancelled:
                    self.failConnection(generation: generation)
                default:
                    break
                }
            }
        }
        handshakeTask?.cancel()
        handshakeTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(12))
            guard !Task.isCancelled, let self, !self.closed,
                  self.connectionGeneration == generation, self.phase != .authenticated else { return }
            self.failConnection(generation: generation)
        }
        connection.start(queue: .main)
    }

    private func beginHandshake(generation: Int) {
        guard phase == .connecting, let connection, connectionGeneration == generation else { return }
        let offeredKeys = keys()
        guard (1...2).contains(offeredKeys.count), offeredKeys.allSatisfy({ $0.count == 32 }) else {
            failConnection(generation: generation)
            return
        }
        let key = P256.KeyAgreement.PrivateKey()
        clientKey = key
        phase = .serverHello
        do {
            let request = Data([1]) + key.publicKey.x963Representation
            let hello = try RelayWire.frame(RelayWire.receiverHello(request, keys: offeredKeys))
            connection.send(content: hello, completion: .contentProcessed { [weak self, weak connection] error in
                DispatchQueue.main.async {
                    guard let self, let connection, self.connection === connection,
                          self.connectionGeneration == generation, !self.closed else { return }
                    if error == nil { self.receiveFrame(generation: generation) }
                    else { self.failConnection(generation: generation) }
                }
            })
        } catch {
            failConnection(generation: generation)
        }
    }

    private func receiveFrame(generation: Int) {
        receiveExact(4, generation: generation) { [weak self] header in
            guard let self else { return }
            let size = header.reduce(0) { ($0 << 8) | Int($1) }
            guard (1...RelayWire.limit).contains(size) else {
                self.failConnection(generation: generation)
                return
            }
            self.receiveExact(size, generation: generation) { [weak self] body in
                guard let self else { return }
                self.process(body, generation: generation)
                if !self.closed, self.connectionGeneration == generation,
                   self.connection != nil, self.phase != .idle {
                    self.receiveFrame(generation: generation)
                }
            }
        }
    }

    private func receiveExact(_ size: Int, generation: Int, deliver: @escaping @MainActor (Data) -> Void) {
        guard let connection, connectionGeneration == generation else { return }
        connection.receive(minimumIncompleteLength: size, maximumLength: size) {
            [weak self, weak connection] data, _, _, error in
            DispatchQueue.main.async {
                guard let self, let connection, self.connection === connection,
                      self.connectionGeneration == generation, !self.closed else { return }
                if error == nil, let data, data.count == size {
                    deliver(data)
                } else {
                    self.failConnection(generation: generation)
                }
            }
        }
    }

    private func process(_ body: Data, generation: Int) {
        lastReceivedAt = .now
        switch phase {
        case .serverHello:
            guard body.count == 98, let clientKey,
                  let verified = keys().lazy.compactMap({ key in
                      try? SecureLink(secret: key, clientKey: clientKey, response: body)
                  }).first else {
                failConnection(generation: generation)
                return
            }
            link = verified
            self.clientKey = nil
            phase = .ready
            var ready = readyFields()
            ready["lan_control_v1"] = "1"
            // A LAN session never rotates pairing keys and never uses the compact form.
            ready.removeValue(forKey: "rekey")
            ready.removeValue(forKey: "rc")
            guard let payload = try? JSONEncoder().encode(ready),
                  sendSealed(payload, generation: generation) else {
                failConnection(generation: generation)
                return
            }
        case .ready:
            guard let payload = openSealed(body),
                  (try? JSONDecoder().decode(Header.self, from: payload))?.type == "ready" else {
                failConnection(generation: generation)
                return
            }
            phase = .authenticated
            isAuthenticated = true
            backoff = .seconds(1)
            handshakeTask?.cancel()
            handshakeTask = nil
            logger.info("LAN control authenticated")
            startHeartbeat(generation: generation)
            onAuthenticated?()
        case .authenticated:
            guard let payload = openSealed(body) else {
                failConnection(generation: generation)
                return
            }
            if interceptHeartbeat(payload, generation: generation) { return }
            if (try? JSONDecoder().decode(Header.self, from: payload))?.type == "lan_promote" {
                onPromote?()
                return
            }
            onPayload?(payload)
        case .idle, .connecting:
            failConnection(generation: generation)
        }
    }

    // MARK: Heartbeat

    private func startHeartbeat(generation: Int) {
        heartbeatTask?.cancel()
        heartbeatTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(15))
                guard !Task.isCancelled, let self, !self.closed,
                      self.connectionGeneration == generation, self.isAuthenticated else { return }
                if self.lastReceivedAt.duration(to: .now) > .seconds(45) {
                    self.failConnection(generation: generation)
                    return
                }
                self.sendHeartbeat(generation: generation)
            }
        }
    }

    private func sendHeartbeat(generation: Int) {
        let ping = ["type": "lan_ping", "id": UUID().uuidString.lowercased()]
        guard let payload = try? JSONEncoder().encode(ping),
              sendSealed(payload, generation: generation) else {
            failConnection(generation: generation)
            return
        }
    }

    /// `lan_ping`/`lan_pong` live and die in the transport layer; the controller
    /// never sees them, on either the active or the muted standby session.
    private func interceptHeartbeat(_ payload: Data, generation: Int) -> Bool {
        guard let header = try? JSONDecoder().decode(Header.self, from: payload),
              header.type == "lan_ping" || header.type == "lan_pong" else { return false }
        if header.type == "lan_ping" {
            var pong = ["type": "lan_pong"]
            if let id = header.id { pong["id"] = id }
            guard let reply = try? JSONEncoder().encode(pong),
                  sendSealed(reply, generation: generation) else {
                failConnection(generation: generation)
                return true
            }
        }
        return true
    }

    // MARK: Sealed frames

    private func sendSealed(_ payload: Data, generation: Int) -> Bool {
        guard var current = link, let connection, connectionGeneration == generation,
              let body = try? current.seal(payload), let framed = try? RelayWire.frame(body) else {
            return false
        }
        link = current
        connection.send(content: framed, completion: .contentProcessed { [weak self, weak connection] error in
            DispatchQueue.main.async {
                guard let self, let connection, self.connection === connection,
                      self.connectionGeneration == generation, !self.closed, error != nil else { return }
                self.failConnection(generation: generation)
            }
        })
        return true
    }

    private func openSealed(_ body: Data) -> Data? {
        guard var current = link, let payload = try? current.open(body) else { return nil }
        link = current
        return payload
    }

    // MARK: Failure and retry

    private func failConnection(generation: Int) {
        guard !closed, connectionGeneration == generation, connection != nil else { return }
        let wasAuthenticated = isAuthenticated
        if let endpoint = connection?.endpoint {
            lastFailedKey = String(describing: endpoint)
        }
        connectionGeneration += 1
        teardownConnection()
        scheduleRetry()
        if wasAuthenticated {
            logger.info("LAN control session lost")
            onClose?()
        }
    }

    private func teardownConnection() {
        heartbeatTask?.cancel()
        heartbeatTask = nil
        handshakeTask?.cancel()
        handshakeTask = nil
        if let connection {
            connection.stateUpdateHandler = nil
            connection.cancel()
        }
        connection = nil
        link = nil
        clientKey = nil
        phase = .idle
        isAuthenticated = false
    }

    private func scheduleRetry() {
        guard !closed, retryTask == nil else { return }
        let delay = backoff
        backoff = min(backoff * 2, .seconds(30))
        retryTask = Task { [weak self] in
            try? await Task.sleep(for: delay)
            guard !Task.isCancelled, let self, !self.closed else { return }
            self.retryTask = nil
            if self.browser == nil { self.startBrowser() }
            self.attemptConnect()
        }
    }
}
