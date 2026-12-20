#if os(iOS)
import ActivityKit

@available(iOS 16.1, *)
struct RelayActivityAttributes: ActivityAttributes {
    typealias ContentState = RelayLiveState
}
#endif

struct RelayLiveState: Codable, Hashable, Sendable {
    enum Bluetooth: String, Codable, Sendable {
        case on, off, unknown
    }

    enum CallTransport: String, Codable, Hashable, Sendable {
        case wifi, bluetooth

        func canReplaceWiFi(after elapsed: Duration?) -> Bool {
            self == .wifi || elapsed.map { $0 >= .milliseconds(350) } != false
        }
    }

    struct RadioLine: Codable, Hashable, Sendable {
        let slot: Int?
        let level: Int?
        let network: String?
        let isDataLine: Bool

        init(label: String, signal: Int?, networkType: Int?, isDataLine: Bool) {
            // Sender prefixes each localized label with its slot, then “ · ” and a private display name.
            let prefix = label.prefix { $0 != "·" }
            let digits = prefix.compactMap(\.wholeNumberValue)
            slot = digits.count == 1 && digits[0] > 0 ? digits[0] : nil
            level = signal.flatMap { (0...4).contains($0) ? $0 : nil }
            network = Self.networkName(networkType)
            self.isDataLine = isDataLine
        }

        static func networkName(_ type: Int?) -> String? {
            switch type {
            case 1, 2, 4, 7, 11, 16: "2G"
            case 3, 5, 6, 8, 9, 10, 12, 14, 15, 17: "3G"
            case 13, 19: "4G"
            case 20: "5G"
            case 18: "Wi-Fi"
            default: nil
            }
        }
    }

    struct PhoneControls: Codable, Hashable, Sendable {
        let internet: Bool?
        let mobileData: Bool?
        let bluetoothTethering: Bool?
        let airplane: Bool?
        let finding: Bool?
        let ringer: Bool?
    }

    let isConnected: Bool
    let bluetooth: Bluetooth
    /// Which local transport carries control. Additive and optional so states
    /// written by older builds still decode (as nil).
    let controlTransport: CallTransport?
    let batteryPercent: Int?
    let internetEnabled: Bool?
    let hotspotEnabled: Bool?
    let wifiEnabled: Bool?
    let phoneControls: PhoneControls?
    let callTransport: CallTransport?
    private let cellularSignals: [Int?]?
    private let radioLines: [RadioLine]?

    var visibleLines: [RadioLine] {
        guard isConnected else { return [] }
        if let radioLines, !radioLines.isEmpty { return Array(radioLines.prefix(8)) }
        let levels = signalLevels
        return levels.enumerated().map { index, level in
            RadioLine(label: levels.count > 1 ? "SIM \(index + 1)" : "", signal: level,
                      networkType: nil, isDataLine: false)
        }
    }

    var showsHotspot: Bool { isConnected && hotspotEnabled == true }

    var signalLevels: [Int?] {
        guard isConnected else { return [] }
        if let radioLines, !radioLines.isEmpty { return radioLines.prefix(8).map(\.level) }
        return (cellularSignals ?? []).prefix(8).map { level in
            level.flatMap { (0...4).contains($0) ? $0 : nil }
        }
    }

    init(isConnected: Bool, bluetooth: Bluetooth, controlTransport: CallTransport? = nil,
         batteryPercent: Int?, internetEnabled: Bool?,
         hotspotEnabled: Bool?, wifiEnabled: Bool? = nil, cellularSignals: [Int?]? = nil, phoneControls: PhoneControls? = nil,
         callTransport: CallTransport? = nil, radioLines: [RadioLine]? = nil) {
        self.isConnected = isConnected
        self.bluetooth = bluetooth
        self.controlTransport = isConnected ? controlTransport : nil
        self.batteryPercent = isConnected ? batteryPercent : nil
        self.internetEnabled = isConnected ? internetEnabled : nil
        self.hotspotEnabled = isConnected ? hotspotEnabled : nil
        self.wifiEnabled = isConnected ? wifiEnabled : nil
        self.radioLines = isConnected ? radioLines.map { Array($0.prefix(8)) } : nil
        self.cellularSignals = isConnected ? cellularSignals : nil
        self.phoneControls = isConnected ? phoneControls : nil
        self.callTransport = isConnected ? callTransport : nil
    }
}
