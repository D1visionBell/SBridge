import Foundation

enum WidgetDestination: String {
    case calls = "app.sbridge.ios.widget://calls"
    case messages = "app.sbridge.ios.widget://messages"
    case status = "app.sbridge.ios.widget://status"

    var url: URL { URL(string: rawValue)! }
}

enum PhoneToolDestination: String, Identifiable {
    case overview, power, internet, hotspot, wifi, mobileNetwork, bluetoothTethering, airplane, find, ringer, carrier

    var id: String { rawValue }
    var kind: String { "sbridge.phone-tools.\(rawValue)" }

    static let switches: [Self] = [.internet, .mobileNetwork, .bluetoothTethering, .airplane, .find, .ringer]
    static func hotspotSymbol(enabled: Bool) -> String { enabled ? "personalhotspot" : "personalhotspot.slash" }

    func switchValue(in state: RelayLiveState?) -> Bool? {
        let controls = state?.phoneControls
        switch self {
        case .internet: return controls?.internet
        case .hotspot: return state?.hotspotEnabled
        case .wifi: return state?.wifiEnabled
        case .mobileNetwork: return controls?.mobileData
        case .bluetoothTethering: return controls?.bluetoothTethering
        case .airplane: return controls?.airplane
        case .find: return controls?.finding
        case .ringer: return controls?.ringer
        case .overview, .power, .carrier: return nil
        }
    }

    var title: LocalizedStringResource {
        switch self {
        case .overview: "Phone Tools"
        case .power: "Android Battery"
        case .internet: "Enable Internet"
        case .hotspot: "Hotspot"
        case .wifi: "Sending Phone Wi-Fi"
        case .mobileNetwork: "Mobile data"
        case .bluetoothTethering: "Bluetooth tethering"
        case .airplane: "Airplane mode"
        case .find: "Find phone"
        case .ringer: "Ringer"
        case .carrier: "Carrier code (USSD)"
        }
    }

    var symbol: String {
        switch self {
        case .overview: "iphone"
        case .power: "battery.75percent"
        case .internet, .hotspot: "personalhotspot"
        case .wifi: "wifi"
        case .mobileNetwork: "antenna.radiowaves.left.and.right"
        case .bluetoothTethering: "point.3.connected.trianglepath.dotted"
        case .airplane: "airplane"
        case .find: "speaker.wave.2"
        case .ringer: "bell"
        case .carrier: "number"
        }
    }
}
