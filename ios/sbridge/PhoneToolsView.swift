import SwiftUI
import NetworkExtension

struct PhoneToolsStatus: Decodable {
    struct Line: Decodable, Identifiable {
        let id: Int
        let label: String
        let ussd: Bool?
        let menu: Bool?
        let signal: Int?
        let network: Int?
        let maximum: Int?
        let choices: [Int]?
    }

    let phone_allowed: Bool
    let radio_allowed: Bool
    let radio_ready: Bool
    let lines: [Line]?
    let data_sim: Int?
    let can_data_sim: Bool?
    let airplane: Bool?
    let bt_tether: Bool?
    let bt_discoverable: Bool?
    let ringer: String?
    let ringer_modes: [String]?
    let find: Bool?
    let finding: Bool?
    let ussd_permission: Bool?

    var quietRingerMode: String? {
        ["silent", "vibrate"].first { ringer_modes?.contains($0) == true }
    }

    var ringerEnabled: Bool? {
        guard phone_allowed, ringer_modes?.contains("normal") == true, quietRingerMode != nil else { return nil }
        switch ringer {
        case "normal": return true
        case "silent", "vibrate": return false
        default: return nil
        }
    }
}

struct PhoneToolsCommand: Encodable {
    let type = "phone_tools_set"
    var id = UUID().uuidString.lowercased()
    let action: String
    var sim: Int? = nil
    var value: Int? = nil
    var enabled: Bool? = nil
    var confirmed: Bool? = nil
    var mode: String? = nil
    var text: String? = nil
    var interactive: Bool? = nil
    var session: String? = nil
    var ssid: String? = nil
    var security: String? = nil
    var network_id: Int? = nil
    var wifi_password: String? = nil
}

struct SenderWiFiNetwork: Decodable, Identifiable {
    let ssid: String
    let security: String
    let network_id: Int?
    let connected: Bool

    var id: String { network_id.map { "saved:" + String($0) } ?? security + ":" + ssid }
    var needsPassword: Bool { network_id == nil && security != "open" }
}

struct PhoneToolsResult: Decodable {
    let outcome: String
    var text: String? = nil
    var session: String? = nil
    var wifi_networks: [SenderWiFiNetwork]? = nil
    var bt_tether: Bool? = nil
    var bt_discoverable: Bool? = nil

    var description: LocalizedStringKey {
        if outcome == "ok", bt_tether == true {
            if bt_discoverable == false {
                return "Bluetooth tethering is on, but the Android phone could not be made visible. Make it visible from the Bluetooth internet card in SBridge Sharing on Android, then tap its name in iPhone Settings › Bluetooth."
            }
            return "Bluetooth tethering is on and the Android phone is visible for a few minutes. Open iPhone Settings › Bluetooth, tap the Android phone’s name, and confirm pairing to connect for internet."
        }
        return switch outcome {
        case "ok": "Confirmed."
        case "unsupported": "This action is unavailable on the Android phone."
        case "invalid": "Enter a valid carrier code or menu option."
        case "busy": "The Android phone is busy. Try again when it’s idle."
        case "expired", "different_screen": "The carrier menu is no longer available. Check the Android phone before opening another menu."
        case "carrier_failed": "The carrier did not complete the request."
        case "carrier_unavailable": "The network has no service for this code."
        case "menu_setup": "Keep the Android phone unlocked and verify Wireless debugging in SBridge to use carrier menus."
        case "alarm_muted": "Turn up the alarm volume on the Android phone."
        case "alarm_dnd": "Do Not Disturb may silence the sound. Check the Android phone."
        case "wifi_off": "Turn on Wi-Fi on the Android phone first."
        case "wifi_missing": "This Wi-Fi network is no longer available. Scan again."
        case "wifi_password": "Check the Wi-Fi password."
        case "wifi_join_failed": "The Android phone couldn’t join this Wi-Fi network."
        default: "Result unconfirmed. Check the Android phone before retrying."
        }
    }
}

@MainActor
struct PhoneToolsView: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    @ObservedObject var relay: RelayController
    var focus: PhoneToolDestination = .overview
    @State private var confirmation: PhoneToolsCommand?
    @State private var changing: PhoneToolDestination?
    @State private var controlError: String?
    @State private var wifiNetworks: [SenderWiFiNetwork]?
    @State private var selectedWiFi: SenderWiFiNetwork?
    @State private var wifiPassword = ""
    @ObservedObject private var tunnel = SenderTunnel.shared
    @State private var confirmTunnel = false

    private static let tools: [PhoneToolDestination] = [
        .wifi, .mobileNetwork, .hotspot, .bluetoothTethering, .internet, .airplane, .ringer, .find
    ]
    private var busy: Bool { changing != nil || relay.phoneToolPending || relay.networkPending }
    private var status: PhoneToolsStatus? { relay.senderStatus?.phone_tools }
    private var scrollTarget: PhoneToolDestination? {
        switch focus {
        case .overview: nil
        case .carrier: status?.phone_allowed == true ? focus : nil
        default: focus
        }
    }

    var body: some View {
        ScrollViewReader { reader in
            Form {
                Section {
                    toolGrid
                } footer: {
                    if status?.bt_tether == true {
                        if status?.bt_discoverable == false {
                            Text("Bluetooth tethering is on. If the Android phone does not appear in iPhone Settings › Bluetooth, turn Bluetooth tethering off and on here, or make the phone visible from SBridge Sharing on Android.")
                        } else {
                            Text("Bluetooth tethering is on. Open iPhone Settings › Bluetooth and tap the Android phone’s name to connect for internet. If it shows “Not Connected”, tap its name again.")
                        }
                    } else if let status, !status.radio_allowed {
                        Text("Allow remote radio controls in Sharing on the Android phone.")
                    } else if status?.radio_allowed == true, status?.radio_ready == false {
                        Text("Open Sharing on the Android phone and set up network controls.")
                    } else if let sender = relay.senderStatus, !sender.network_allowed {
                        Text("Allow remote network control on the Android phone.")
                    } else if relay.senderStatus?.network_ready == false {
                        Text("Open Sharing on the Android phone and set up network controls.")
                    } else if relay.senderStatus?.hotspotEnabled == true || relay.senderStatus?.internetSharingEnabled == true {
                        Text(receiverText("Join the sender’s hotspot in Settings → Wi-Fi. Its VPN may not cover connected devices."))
                    }
                }
                if relay.status == .connected || tunnel.active { vpnSection }
                if relay.status == .connected { wifiSection }
                if busy || controlError != nil || relay.phoneToolResult != nil || relay.networkFailed {
                    Section {
                        if busy {
                            ProgressView("Waiting for the Android phone…")
                        } else if let controlError {
                            Text(controlError)
                        } else if relay.networkFailed {
                            Text("Change unconfirmed. Check the Android phone before retrying.")
                        } else if let result = relay.phoneToolResult {
                            Text(result.description)
                                .foregroundStyle(result.outcome == "ok" ? Color.secondary : Color.primary)
                        }
                    }
                }
                if relay.status != .connected {
                    Text("Connect to the Android phone to use these tools.")
                } else if let status {
                    let lines = Array((status.lines ?? []).prefix(8))
                    handsetSection(status)
                    radioSections(status, lines: lines)
                    if status.phone_allowed {
                        CarrierToolSection(relay: relay, lines: lines)
                            .id(PhoneToolDestination.carrier)
                    }
                } else if relay.senderStatus != nil {
                    Text("Update SBridge on the Android phone to use Phone Tools.")
                }
            }
            .tint(Color.primary)
            .task(id: scrollTarget) {
                if let scrollTarget { reader.scrollTo(scrollTarget, anchor: .top) }
            }
        }
        .navigationTitle("Phone Tools")
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: relay.senderStatus?.wifiEnabled) { value in
            if value != true { wifiNetworks = nil }
        }
        .task { await tunnel.refresh(relay: relay) }
        .alert(receiverText("Use Sender VPN?"), isPresented: $confirmTunnel) {
            Button(receiverText("Connect")) { Task { await tunnel.connect(relay: relay) } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text(receiverText("SBridge sends internet traffic and DNS through an encrypted tunnel to the paired sender and its VPN. The sender can see destinations. SBridge does not store browsing history. This may replace an existing VPN."))
        }
        .alert("Change network setting?", isPresented: Binding(
            get: { confirmation != nil },
            set: { if !$0 { confirmation = nil } }
        ), presenting: confirmation) { action in
            Button("Cancel", role: .cancel) {}
            Button("Continue") {
                controlError = nil
                relay.usePhoneTool(action)
            }
        } message: { action in
            if action.action == "airplane", action.enabled == true {
                Text("SBridge will try to keep Bluetooth on. If the link isn’t confirmed, Android will try to turn off airplane mode after 45 seconds.")
            } else {
                Text("This change may interrupt the link to your Android phone.")
            }
        }
        .alert("Wi-Fi Password", isPresented: Binding(
            get: { selectedWiFi != nil },
            set: { if !$0 { selectedWiFi = nil } }
        ), presenting: selectedWiFi) { network in
            SecureField("Password", text: $wifiPassword)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
            Button("Join") {
                joinWiFi(network, password: wifiPassword)
                wifiPassword = ""
            }
            .disabled(wifiPassword.isEmpty)
            Button("Cancel", role: .cancel) { wifiPassword = "" }
        } message: { network in
            Text(verbatim: network.ssid)
        }
    }

    private var toolGrid: some View {
        let live = relay.liveStatusState
        let columns = [GridItem(.adaptive(minimum: typeSize.isAccessibilitySize ? 184 : 88,
                                          maximum: typeSize.isAccessibilitySize ? 320 : 156), spacing: 10)]
        return LazyVGrid(columns: columns, alignment: .leading, spacing: 10) {
            ForEach(Self.tools) { tool in
                toolCard(tool, value: tool.switchValue(in: live))
                    .id(tool)
            }
            card(title: Text("Battery"), symbol: PhoneToolDestination.power.symbol,
                 value: live.batteryPercent.map { Text(Double($0) / 100, format: .percent.precision(.fractionLength(0))) }
                    ?? Text("Unavailable"))
                .accessibilityElement(children: .combine)
                .id(PhoneToolDestination.power)
        }
        .padding(.vertical, 4)
        .listRowInsets(EdgeInsets(top: 0, leading: 0, bottom: 0, trailing: 0))
        .listRowBackground(Color.clear)
    }

    private func toolCard(_ tool: PhoneToolDestination, value: Bool?) -> some View {
        let title = tool == .wifi ? Text("Wi-Fi") : Text(String(localized: tool.title))
        let state: Text = switch value {
        case true?: Text("On")
        case false?: Text("Off")
        case nil: Text("Unavailable")
        }
        let symbol = switch tool {
        case .wifi where value == false: "wifi.slash"
        case .hotspot: PhoneToolDestination.hotspotSymbol(enabled: value == true)
        case .ringer where value == false: "bell.slash"
        default: tool.symbol
        }
        return Button {
            if let value { change(tool, to: !value) }
        } label: {
            card(title: title, symbol: symbol, value: state, active: value == true, pending: changing == tool)
        }
        .buttonStyle(PhoneToolCardButtonStyle())
        .disabled(busy || value == nil)
        .accessibilityLabel(title)
        .accessibilityValue(changing == tool ? Text("Waiting for the Android phone…") : state)
    }

    private func card(title: Text, symbol: String, value: Text, active: Bool = false, pending: Bool = false) -> some View {
        let shape = RoundedRectangle(cornerRadius: 18, style: .continuous)
        let accent = Color(uiColor: .link)
        return Color.clear.aspectRatio(1, contentMode: .fit)
            .overlay {
                VStack(alignment: .leading, spacing: 4) {
                    if pending {
                        ProgressView().accessibilityHidden(true)
                    } else {
                        Image(systemName: symbol)
                            .font(.title3.weight(.semibold))
                            .foregroundStyle(active ? accent : Color.secondary)
                            .accessibilityHidden(true)
                    }
                    Spacer(minLength: 4)
                    title.font(.subheadline.weight(.semibold)).lineLimit(3)
                    value.font(.caption.monospacedDigit()).foregroundStyle(.secondary).lineLimit(2)
                }
                .minimumScaleFactor(0.75)
                .padding(10)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            }
            .background(active ? accent.opacity(0.16) : Color(uiColor: .secondarySystemGroupedBackground), in: shape)
            .overlay { shape.strokeBorder(active ? accent.opacity(0.45) : Color.primary.opacity(0.10)) }
            .contentShape(shape)
    }

    private func change(_ tool: PhoneToolDestination, to enabled: Bool) {
        guard !busy else { return }
        controlError = nil
        if tool == .airplane && enabled {
            confirm(PhoneToolsCommand(action: "airplane", enabled: true))
            return
        }
        changing = tool
        Task {
            defer { changing = nil }
            do {
                try await relay.setPhoneToolFromControl(tool, enabled: enabled)
            } catch {
                controlError = error.localizedDescription
            }
        }
    }

    private var vpnSection: some View {
        Section {
            if tunnel.active {
                if tunnel.status == .reasserting {
                    Label(senderHealthText("Traffic blocked until VPN reconnects or you stop sharing."), systemImage: "exclamationmark.triangle")
                    if tunnel.recovering { ProgressView(senderHealthText("Restoring VPN…")) }
                    else {
                        Button(senderHealthText("Retry VPN")) { tunnel.recover(resetAttempts: true) }
                            .disabled(!relay.canRepairVPN)
                    }
                } else if tunnel.status == .connected {
                    Label(receiverText("Connected to Sender VPN"), systemImage: "lock.shield")
                } else {
                    ProgressView(receiverText("Updating VPN…"))
                }
                Button(receiverText("Stop VPN sharing"), role: .destructive) {
                    tunnel.stop()
                    relay.stopVPNShare()
                }
            } else if tunnel.busy {
                ProgressView(receiverText("Updating VPN…"))
            } else if relay.senderStatus?.vpn_tunnel == true {
                if relay.senderStatus?.vpn_allowed == true {
                    Button(receiverText("Connect to Sender VPN")) { confirmTunnel = true }
                    if tunnel.failed { Text(receiverText("Check the hotspot and VPN permission, then retry.")).foregroundStyle(.secondary) }
                } else {
                    Text(receiverText("Connect a VPN on the sender that includes SBridge."))
                }
            } else if relay.senderStatus?.vpn_allowed == true {
                if let host = relay.senderStatus?.vpn_host, LanAudio.isLocalAddress(host),
                   let port = relay.senderStatus?.vpn_port, (1...65535).contains(port) {
                    LabeledContent(receiverText("Proxy server")) { Text(verbatim: host).textSelection(.enabled) }
                    LabeledContent(receiverText("Proxy port")) { Text(verbatim: String(port)).textSelection(.enabled) }
                    Button(receiverText("Stop VPN sharing"), role: .destructive) { relay.stopVPNShare() }
                } else {
                    Button(receiverText("Get Wi-Fi proxy settings")) { relay.requestVPNShare() }
                }
            } else {
                Text(receiverText("Allow VPN sharing for this iPhone in Sharing on the sender."))
            }
        } header: {
            Text(receiverText("Sender VPN"))
        } footer: {
            if relay.senderStatus?.vpn_allowed == true && relay.senderStatus?.vpn_tunnel != true {
                Text(receiverText("In Settings → Wi-Fi → ⓘ → Configure Proxy, choose Manual. Enter the server and port without authentication. Only HTTPS apps that use the proxy are covered. Turn the proxy off when finished or after one hour."))
            } else {
                Text(receiverText("Join the sender’s trusted hotspot. Turn off any manual Wi-Fi proxy before connecting."))
            }
        }
    }

    private var wifiSection: some View {
        Section("Sending Phone Wi-Fi") {
            if relay.senderStatus?.wifiEnabled == true {
                Button("Scan for Wi-Fi Networks", action: scanWiFi)
                    .disabled(busy)
                if let wifiNetworks, wifiNetworks.isEmpty { Text("No Wi-Fi networks found.").foregroundStyle(.secondary) }
                ForEach(wifiNetworks ?? []) { network in
                    Button {
                        if network.needsPassword {
                            wifiPassword = ""
                            selectedWiFi = network
                        } else {
                            joinWiFi(network, password: nil)
                        }
                    } label: {
                        HStack {
                            Text(verbatim: network.ssid)
                            Spacer()
                            if network.connected { Image(systemName: "checkmark").accessibilityLabel("Connected") }
                            else if network.security != "open" { Image(systemName: "lock").accessibilityLabel("Secured network") }
                        }
                    }
                    .disabled(busy || network.connected)
                }
            } else if relay.senderStatus?.network_allowed == false {
                Text("Allow remote network control on the Android phone.").foregroundStyle(.secondary)
            } else if relay.senderStatus?.wifiEnabled == nil {
                Text("Wi-Fi controls require updated SBridge on Android and network setup.").foregroundStyle(.secondary)
            } else {
                Text("Turn on Wi-Fi to view networks.").foregroundStyle(.secondary)
            }
        }
    }

    private func scanWiFi() {
        controlError = nil
        relay.usePhoneTool(PhoneToolsCommand(action: "wifi_scan")) { result in
            if relay.senderStatus?.wifiEnabled == true, result.outcome == "ok" {
                wifiNetworks = result.wifi_networks ?? []
            }
        }
    }

    private func joinWiFi(_ network: SenderWiFiNetwork, password: String?) {
        controlError = nil
        relay.usePhoneTool(PhoneToolsCommand(action: "wifi_join", ssid: network.ssid, security: network.security,
                                           network_id: network.network_id, wifi_password: password)) { result in
            if result.outcome == "ok" { scanWiFi() }
        }
    }

    @ViewBuilder private func radioSections(_ status: PhoneToolsStatus, lines: [PhoneToolsStatus.Line]) -> some View {
        Section {
            if !status.radio_allowed {
                Label("Allow remote radio controls in Sharing on the Android phone.",
                      systemImage: "antenna.radiowaves.left.and.right")
            } else {
                let dataLabel = lines.first { $0.id == status.data_sim }?.label
                if status.can_data_sim == true, lines.count > 1 {
                    Menu {
                        ForEach(lines) { line in
                            Button {
                                confirm(PhoneToolsCommand(action: "data_sim", sim: line.id))
                            } label: {
                                if line.id == status.data_sim { Label(line.label, systemImage: "checkmark") }
                                else { Text(line.label) }
                            }.disabled(line.id == status.data_sim)
                        }
                    } label: { radioValue("Default data SIM", icon: "simcard", value: dataLabel, isMenu: true) }
                    .disabled(busy)
                } else {
                    radioValue("Default data SIM", icon: "simcard", value: dataLabel)
                }
            }
        } header: {
            Text("Mobile network")
        } footer: {
            if status.radio_allowed, !status.radio_ready, !relay.phoneToolPending {
                Text("Open Sharing on the Android phone and set up network controls.")
            }
        }

        if status.radio_allowed {
            Section("SIM cards") {
                if lines.isEmpty {
                    Label("No active SIMs are available.", systemImage: "simcard")
                }
                ForEach(lines) { line in
                    lineStatus(line, currentDataSIM: line.id == status.data_sim)
                }
            }
        }
    }

    @ViewBuilder private func lineStatus(_ line: PhoneToolsStatus.Line, currentDataSIM: Bool) -> some View {
        let choices = (line.choices ?? []).filter { (2...5).contains($0) }
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .center, spacing: 12) {
                Image(systemName: "simcard")
                    .frame(width: 30, height: 30)
                    .capsuleGlass()
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 3) {
                    Text(line.label).font(.headline)
                    Text(networkLabel(line.network)).font(.subheadline).foregroundStyle(.secondary)
                }
                Spacer(minLength: 4)
                if let signal = line.signal, (0...4).contains(signal) {
                    RelaySignalBars(level: signal)
                        .accessibilityLabel(sbText("Signal %lld of 4", Int64(signal)))
                } else {
                    Image(systemName: "minus")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .accessibilityLabel("Signal unknown")
                }
                if currentDataSIM {
                    Image(systemName: "checkmark.circle.fill")
                        .accessibilityLabel("Default data SIM")
                }
            }
            .accessibilityElement(children: .combine)
            if let maximum = line.maximum, (2...5).contains(maximum) {
                let value = sbText("%lldG", Int64(maximum))
                if choices.count > 1 {
                    Menu {
                        ForEach(choices, id: \.self) { choice in
                            Button {
                                confirm(PhoneToolsCommand(action: "network_type", sim: line.id, value: choice))
                            } label: {
                                let title = sbText("%lldG", Int64(choice))
                                if choice == maximum { Label(title, systemImage: "checkmark") }
                                else { Text(title) }
                            }.disabled(choice == maximum)
                        }
                    } label: { radioValue("Preferred network", icon: "antenna.radiowaves.left.and.right", value: value, isMenu: true) }
                    .disabled(busy)
                } else {
                    radioValue("Preferred network", icon: "antenna.radiowaves.left.and.right", value: value)
                }
            }
        }
        .padding(.vertical, 6)
    }

    private func handsetSection(_ status: PhoneToolsStatus) -> some View {
        Section("Phone") {
            if !status.phone_allowed {
                Text("Allow Phone Tools in Sharing on the Android phone.")
            } else {
                if let modes = status.ringer_modes, !modes.isEmpty {
                    Menu {
                        ForEach(modes, id: \.self) { mode in
                            Button(ringerLabel(mode)) {
                                relay.usePhoneTool(PhoneToolsCommand(action: "ringer", mode: mode))
                            }.disabled(mode == status.ringer)
                        }
                    } label: { LabeledContent("Ringer mode") { Text(ringerLabel(status.ringer)) } }
                    .disabled(busy)
                } else {
                    LabeledContent("Ringer mode") { Text(ringerLabel(status.ringer)) }
                }
            }
        }
    }

    private func radioValue(_ label: LocalizedStringKey, icon: String, value: String?, isMenu: Bool = false) -> some View {
        LabeledContent {
            HStack(spacing: 5) {
                if let value { Text(value) } else { Text("Unknown") }
                if isMenu {
                    Image(systemName: "chevron.up.chevron.down")
                        .font(.caption2.weight(.semibold))
                        .accessibilityHidden(true)
                }
            }
        } label: {
            Label(label, systemImage: icon)
        }
    }

    private func confirm(_ command: PhoneToolsCommand) {
        var proposed = command
        proposed.confirmed = true
        confirmation = proposed
    }

    private func ringerLabel(_ mode: String?) -> LocalizedStringKey {
        switch mode {
        case "normal": "Ring"
        case "vibrate": "Vibrate"
        case "silent": "Silent"
        default: "Unknown"
        }
    }

    private func networkLabel(_ type: Int?) -> LocalizedStringKey {
        if type == 18 { return "Wi-Fi calling network" }
        return LocalizedStringKey(RelayLiveState.RadioLine.networkName(type) ?? "Connected network unknown")
    }
}

private struct PhoneToolCardButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.opacity(configuration.isPressed ? 0.70 : 1)
    }
}

@MainActor
struct CarrierToolSection: View {
    @ObservedObject var relay: RelayController
    let lines: [PhoneToolsStatus.Line]
    @State private var entry: CarrierEntry?

    private var eligible: [PhoneToolsStatus.Line] { lines.filter { $0.ussd == true } }
    private var busy: Bool { relay.phoneToolPending || relay.networkPending }

    var body: some View {
        Section("Carrier code (USSD)") {
            if !relay.carrierPending, let session = relay.carrierSession {
                if let answer = relay.carrierText { response(answer) }
                Button("Reply") { entry = CarrierEntry(session: session) }.disabled(busy)
                Button("Cancel carrier menu", role: .destructive) {
                    relay.usePhoneTool(PhoneToolsCommand(action: "ussd_cancel", session: session))
                }.disabled(busy)
            } else if relay.carrierPending {
                ProgressView("Waiting for the Android phone…")
            } else {
                if let answer = relay.carrierText { response(answer) }
                if eligible.isEmpty {
                    if relay.senderStatus?.phone_tools?.ussd_permission == true {
                        Text("No active SIMs are available.")
                    } else {
                        Text("Allow Phone permissions on the Android phone to send a carrier code.")
                    }
                } else {
                    Menu {
                        ForEach(eligible) { line in
                            if line.menu == true {
                                Menu(line.label) {
                                    Button("Open carrier menu") { compose(on: line, interactive: true) }
                                    Button("Send code") { compose(on: line, interactive: false) }
                                }
                            } else {
                                Button(line.label) { compose(on: line, interactive: false) }
                            }
                        }
                    } label: {
                        Label("Carrier code (USSD)", systemImage: "number")
                    }
                    .disabled(busy)
                }
            }
            if let result = relay.carrierResult, result.outcome != "ok", !relay.carrierPending {
                Text(result.description).font(.footnote).foregroundStyle(.secondary)
            }
        }
        .sheet(item: $entry) { entry in
            CarrierCodeSheet(entry: entry) { relay.usePhoneTool($0) }
        }
    }

    private func compose(on line: PhoneToolsStatus.Line, interactive: Bool) {
        entry = CarrierEntry(sim: line.id, interactive: interactive)
    }

    private func response(_ answer: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Carrier response").font(.headline)
            Text(answer).textSelection(.enabled)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

}

struct CarrierEntry: Identifiable {
    let id = UUID()
    var sim: Int? = nil
    var interactive = false
    var session: String? = nil

    static func isCode(_ value: String) -> Bool {
        value.hasSuffix("#") && (value.hasPrefix("*") || value.hasPrefix("#"))
    }

    func command(for input: String) -> PhoneToolsCommand? {
        let text = input.trimmingCharacters(in: .whitespacesAndNewlines).map { character -> String in
            if let scalar = character.unicodeScalars.first, character.unicodeScalars.count == 1,
               CharacterSet.decimalDigits.contains(scalar), let digit = character.wholeNumberValue {
                return String(digit)
            }
            return String(character)
        }.joined()
        let pattern = session == nil ? "^[*#][0-9*#]{1,30}#$" : "^[0-9*#]{1,32}$"
        guard text.range(of: pattern, options: .regularExpression) != nil else { return nil }
        return PhoneToolsCommand(action: session == nil ? "ussd_send" : "ussd_reply",
                                 sim: sim, text: text, interactive: interactive, session: session)
    }

    var title: LocalizedStringKey {
        if session != nil { "Reply" }
        else if interactive { "Open carrier menu" }
        else { "Send code" }
    }
}

@MainActor
private struct CarrierCodeSheet: View {
    let entry: CarrierEntry
    let send: (PhoneToolsCommand) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var input = ""
    @State private var invalid = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField(entry.session == nil ? LocalizedStringKey("Carrier code (USSD)") :
                        LocalizedStringKey("Reply"), text: $input)
                        .keyboardType(.phonePad)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .environment(\.layoutDirection, .leftToRight)
                    if invalid { Text("Enter a valid carrier code or menu option.").foregroundStyle(.red) }
                    submitButton
                } footer: {
                    if entry.session != nil {
                        Text("Enter a menu option using digits, * or #.")
                    } else {
                        Text("Use a code from your carrier, such as *123#. Carrier charges may apply.")
                    }
                }
            }
            .navigationTitle(entry.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
    }

    @ViewBuilder private var submitButton: some View {
        let button = Button("Send", action: submit)
            .frame(minHeight: 44)
        if #available(iOS 26, *) {
            button.buttonStyle(.glassProminent).buttonBorderShape(.capsule)
        } else {
            button.buttonStyle(.borderedProminent)
        }
    }

    private func submit() {
        guard let command = entry.command(for: input) else { invalid = true; return }
        send(command)
        dismiss()
    }
}
