import ActivityKit
import SwiftUI
import WidgetKit

@available(iOS 16.2, *)
struct RelayStatusWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: RelayActivityAttributes.self) { context in
            lockScreenCard(context.state)
                .activityBackgroundTint(Color(uiColor: .systemBackground).opacity(0.78))
                .activitySystemActionForegroundColor(.primary)
                .widgetURL(WidgetDestination.status.url)
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    HStack(spacing: 8) {
                        RelayStatusBadge(state: context.state).connectionIcon
                        RelayStatusBadge(state: context.state).connection.font(.caption.bold())
                        if let transport = context.state.callTransport {
                            CallTransportIcon(transport: transport)
                                .font(.caption.weight(.semibold))
                        }
                    }
                }
                DynamicIslandExpandedRegion(.trailing) {
                    RelayStatusBadge(state: context.state).compactBattery
                }
                DynamicIslandExpandedRegion(.bottom) {
                    dashboard(context.state)
                        .padding(.top, 6)
                }
            } compactLeading: {
                if let transport = context.state.callTransport {
                    CallTransportIcon(transport: transport)
                } else {
                    RelaySignalIndicator(state: context.state)
                }
            } compactTrailing: {
                accessory(context.state)
            } minimal: {
                if let transport = context.state.callTransport {
                    CallTransportIcon(transport: transport)
                } else if context.state.batteryPercent != nil || context.state.showsHotspot {
                    accessory(context.state)
                } else {
                    RelaySignalIndicator(state: context.state)
                }
            }
            .widgetURL(WidgetDestination.status.url)
        }
    }

    private func accessory(_ state: RelayLiveState) -> some View {
        let badge = RelayStatusBadge(state: state)
        return ViewThatFits(in: .horizontal) {
            HStack(spacing: 4) {
                badge.hotspotIcon
                badge.compactBattery
            }
            .fixedSize()
            badge.compactBattery
        }
    }

    private func lockScreenCard(_ state: RelayLiveState) -> some View {
        let badge = RelayStatusBadge(state: state)
        return VStack(alignment: .leading, spacing: 9) {
            HStack(spacing: 6) {
                badge.connectionIcon
                Text(verbatim: "SBridge").font(.subheadline.bold())
                badge.connection
                    .font(.caption.weight(.medium))
                    .foregroundStyle(.secondary)
                Spacer(minLength: 2)
                if let transport = state.callTransport {
                    CallTransportIcon(transport: transport)
                        .font(.caption.bold())
                        .foregroundStyle(.blue)
                }
                if let battery = state.batteryPercent {
                    batteryGauge(battery)
                }
            }
            dashboard(state)
        }
        .lineLimit(1)
        .minimumScaleFactor(0.75)
        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
        .padding(.horizontal, 14)
        .padding(.vertical, 11)
    }

    private func batteryGauge(_ percent: Int) -> some View {
        let value = Double(percent) / 100
        return HStack(spacing: 5) {
            Text(value, format: .percent.precision(.fractionLength(0)))
                .font(.caption.bold().monospacedDigit())
            HStack(spacing: 1) {
                RoundedRectangle(cornerRadius: 3)
                    .strokeBorder(.secondary, lineWidth: 1)
                    .frame(width: 23, height: 12)
                    .overlay(alignment: .leading) {
                        RoundedRectangle(cornerRadius: 1.5)
                            .fill(percent <= 20 ? Color.red : Color.green)
                            .frame(width: 19 * value, height: 8)
                            .padding(.leading, 2)
                    }
                Capsule().fill(.secondary).frame(width: 2, height: 5)
            }
            .environment(\.layoutDirection, .leftToRight)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text("Android Battery"))
        .accessibilityValue(Text(value, format: .percent.precision(.fractionLength(0))))
    }

    private func dashboard(_ state: RelayLiveState) -> some View {
        let lines = state.visibleLines
        return VStack(spacing: 9) {
            if !lines.isEmpty {
                HStack(spacing: 6) {
                    ForEach(lines.indices.prefix(2), id: \.self) { index in
                        RadioTile(line: lines[index])
                    }
                    if lines.count > 2 {
                        Text(verbatim: "+\(lines.count - 2)").font(.caption.bold())
                    }
                }
            }
            if state.isConnected {
                HStack(spacing: 4) {
                    statusIcon("Internet", "globe", state.internetEnabled)
                    statusIcon("Wi-Fi", "wifi", state.wifiEnabled)
                    statusIcon("Hotspot", "personalhotspot", state.hotspotEnabled)
                    statusIcon("iPhone Bluetooth", "iphone.radiowaves.left.and.right", bluetoothPower(state.bluetooth))
                    if let controls = state.phoneControls {
                        if let on = controls.bluetoothTethering { statusIcon("Bluetooth tethering", "link", on) }
                        if let on = controls.airplane { statusIcon("Airplane mode", "airplane", on) }
                        if let on = controls.finding { statusIcon("Find phone", "location.fill", on) }
                        if let on = controls.ringer { statusIcon("Ringer", on ? "bell.fill" : "bell.slash", on) }
                    }
                }
            } else {
                HStack {
                    Text("iPhone Bluetooth")
                    Spacer()
                    WidgetStatusDot.label(bluetoothPower(state.bluetooth))
                }
                .font(.caption)
                .foregroundStyle(.secondary)
            }
        }
    }

    private func statusIcon(_ title: LocalizedStringKey, _ symbol: String, _ value: Bool?) -> some View {
        Image(systemName: symbol)
            .font(.system(size: 13, weight: .semibold))
            .foregroundStyle(value == true ? Color.blue : Color.secondary)
            .frame(maxWidth: .infinity, minHeight: 27)
            .background((value == true ? Color.blue : Color.primary).opacity(value == true ? 0.14 : 0.05), in: Capsule())
            .overlay(alignment: .bottomTrailing) {
                if value == nil {
                    Image(systemName: "questionmark.circle.fill").font(.system(size: 10)).foregroundStyle(.secondary)
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(title))
            .accessibilityValue(WidgetStatusDot.label(value))
    }

    private func bluetoothPower(_ bluetooth: RelayLiveState.Bluetooth) -> Bool? {
        switch bluetooth {
        case .on: true
        case .off: false
        case .unknown: nil
        }
    }

}

private struct RadioTile: View {
    let line: RelayLiveState.RadioLine

    private var title: Text {
        if let slot = line.slot { return Text(verbatim: "SIM \(slot)") }
        return Text("Mobile network")
    }

    var body: some View {
        HStack(spacing: 5) {
            if let level = line.level {
                RelaySignalBars(level: level, scale: 1.5, tint: level <= 1 ? .orange : .primary)
            } else {
                Image(systemName: "questionmark.circle").foregroundStyle(.secondary)
            }
            title.font(.caption.bold())
            if line.isDataLine {
                Image(systemName: "arrow.up.arrow.down").font(.system(size: 10, weight: .bold)).foregroundStyle(.blue)
            }
            Spacer(minLength: 0)
            if let network = line.network {
                Text(verbatim: network).font(.caption2.bold()).foregroundStyle(.secondary)
            }
        }
        .lineLimit(1)
        .minimumScaleFactor(0.75)
        .padding(.horizontal, 9)
        .frame(maxWidth: .infinity, minHeight: 36)
        .background((line.isDataLine ? Color.blue : Color.primary).opacity(line.isDataLine ? 0.12 : 0.055),
                    in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(title)
        .accessibilityValue(Text(verbatim: [
            line.level.map { "\($0)/4" } ?? String(localized: "Unavailable"),
            line.network, line.isDataLine ? String(localized: "Mobile data") : nil
        ].compactMap { $0 }.joined(separator: ", ")))
    }
}

private enum WidgetStatusDot {
    static func label(_ value: Bool?) -> Text {
        switch value {
        case true?: Text("On")
        case false?: Text("Off")
        case nil: Text("Unavailable")
        }
    }
}
