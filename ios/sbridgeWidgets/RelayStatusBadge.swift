import SwiftUI

struct RelayStatusBadge: View {
    let state: RelayLiveState

    var body: some View {
        HStack(spacing: 8) {
            connectionIcon
            if state.hotspotEnabled != nil || state.batteryPercent != nil {
                Divider().frame(height: 14).accessibilityHidden(true)
            }
            hotspotIcon
            compactBattery
        }
        .font(.caption.weight(.semibold))
        .lineLimit(1)
        .padding(.leading, 8)
        .padding(.trailing, 12)
        .padding(.vertical, 3)
        .background(.regularMaterial, in: Capsule())
        .overlay { Capsule().strokeBorder(Color.primary.opacity(0.12), lineWidth: 1) }
        .accessibilityElement(children: .combine)
    }

    var connectionIcon: some View {
        Image(systemName: !state.isConnected
            ? "antenna.radiowaves.left.and.right.slash"
            : state.controlTransport == .wifi ? "wifi" : "antenna.radiowaves.left.and.right")
            .font(.system(size: 17, weight: .semibold))
            .frame(width: 26, height: 26)
            .foregroundStyle(state.isConnected ? Color.blue : Color.secondary)
            .accessibilityLabel(connection)
    }

    var connection: Text {
        if !state.isConnected { return Text("Disconnected") }
        return state.controlTransport == .wifi ? Text("Connected via Wi-Fi") : Text("Connected via Bluetooth")
    }

    @ViewBuilder
    var hotspotIcon: some View {
        if let enabled = state.hotspotEnabled {
            Image(systemName: PhoneToolDestination.hotspotSymbol(enabled: enabled))
                .font(.caption.weight(.semibold))
                .foregroundStyle(enabled ? Color(uiColor: .systemGreen) : Color.secondary)
                .accessibilityLabel(Text("Hotspot"))
                .accessibilityValue(enabled ? Text("On") : Text("Off"))
        }
    }

    @ViewBuilder
    var compactBattery: some View {
        if let value = state.batteryPercent {
            Image(systemName: "battery.0percent")
                .resizable()
                .scaledToFit()
                .frame(width: 26, height: 14)
                .foregroundStyle(.secondary)
                .overlay {
                    Text(value, format: .number.grouping(.never))
                        .font(.system(size: 9, weight: .bold, design: .rounded).monospacedDigit())
                        .foregroundStyle(.primary)
                        .offset(x: -1)
                }
                .environment(\.layoutDirection, .leftToRight)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(Text("Android Battery"))
                .accessibilityValue(Text(Double(value) / 100, format: .percent.precision(.fractionLength(0))))
        }
    }
}

struct CallTransportIcon: View {
    let transport: RelayLiveState.CallTransport

    var body: some View {
        Group {
            if transport == .wifi {
                Image(systemName: "wifi")
            } else {
                Path { path in
                    path.addLines([CGPoint(x: 4, y: 4), CGPoint(x: 12, y: 11), CGPoint(x: 8, y: 15), CGPoint(x: 8, y: 1),
                                   CGPoint(x: 12, y: 5), CGPoint(x: 4, y: 12)])
                }
                .stroke(style: StrokeStyle(lineWidth: 1.4, lineCap: .round, lineJoin: .round))
                .frame(width: 16, height: 16)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(transport == .wifi ? Text("Call audio over Wi-Fi") : Text("Call audio over Bluetooth"))
    }
}

struct RelaySignalIndicator: View {
    let state: RelayLiveState
    var limit = 2

    @ViewBuilder
    var body: some View {
        let levels = Array(state.signalLevels.prefix(limit))
        if !state.isConnected {
            RelayStatusBadge(state: state).connectionIcon
        } else if levels.isEmpty {
            Image(systemName: "waveform")
                .font(.footnote.weight(.semibold))
                .accessibilityLabel(RelayStatusBadge(state: state).connection)
        } else {
            VStack(alignment: .leading, spacing: 2) {
                ForEach(levels.indices, id: \.self) { index in
                    if let level = levels[index] {
                        RelaySignalBars(level: level)
                    } else {
                        Image(systemName: "questionmark")
                            .font(.system(size: 9, weight: .semibold))
                            .frame(width: 14.5, height: 10)
                    }
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text("Android Cellular Signal"))
            .accessibilityValue(Text(verbatim: levels.map { level in
                level.map { "\($0)/4" } ?? String(localized: "Unavailable")
            }.joined(separator: ", ")))
        }
    }
}

struct RelaySignalBars: View {
    let level: Int
    var scale: CGFloat = 1
    var tint: Color = .primary

    var body: some View {
        HStack(alignment: .bottom, spacing: 1.5 * scale) {
            ForEach(0..<4) { bar in
                Capsule()
                    .fill(bar < level ? tint : Color.primary.opacity(0.24))
                    .frame(width: 2.5 * scale, height: CGFloat(4 + 2 * bar) * scale)
            }
        }
        .environment(\.layoutDirection, .leftToRight)
        .accessibilityElement(children: .ignore)
    }
}
