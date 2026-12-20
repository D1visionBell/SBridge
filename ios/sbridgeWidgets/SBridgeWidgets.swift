import AppIntents
import SwiftUI
import UserNotifications
import WidgetKit

@main
enum SBridgeWidgetExtension {
    @MainActor static func main() {
        // Register one configuration for the same widget kind on each OS version.
        if #available(iOS 17, *) {
            SBridgeWidgetBundle<SBridgeWidgets>.main()
        } else {
            SBridgeWidgetBundle<LegacySBridgeWidgets>.main()
        }
    }
}

private struct SBridgeWidgetBundle<HomeWidget: Widget>: WidgetBundle {
    var body: some Widget {
        HomeWidget()
        if #available(iOS 16.2, *) {
            RelayStatusWidget()
        }
        if #available(iOS 18, *) {
            SBridgeHotspotControl()
            AndroidBatteryControl()
            SenderWiFiControl()
            PhoneToolControl<PhoneToolTarget.Overview>()
            PhoneToolSwitch<PhoneToolTarget.Internet>()
            PhoneToolSwitch<PhoneToolTarget.MobileNetwork>()
            PhoneToolSwitch<PhoneToolTarget.BluetoothTethering>()
            PhoneToolSwitch<PhoneToolTarget.Airplane>()
            PhoneToolSwitch<PhoneToolTarget.Find>()
            PhoneToolSwitch<PhoneToolTarget.Ringer>()
            PhoneToolControl<PhoneToolTarget.Carrier>()
        }
    }
}

private protocol PhoneToolControlTarget {
    static var tool: PhoneToolDestination { get }
}

private enum PhoneToolTarget {
    enum Overview: PhoneToolControlTarget { static let tool = PhoneToolDestination.overview }
    enum Internet: PhoneToolControlTarget { static let tool = PhoneToolDestination.internet }
    enum MobileNetwork: PhoneToolControlTarget { static let tool = PhoneToolDestination.mobileNetwork }
    enum BluetoothTethering: PhoneToolControlTarget { static let tool = PhoneToolDestination.bluetoothTethering }
    enum Airplane: PhoneToolControlTarget { static let tool = PhoneToolDestination.airplane }
    enum Find: PhoneToolControlTarget { static let tool = PhoneToolDestination.find }
    enum Ringer: PhoneToolControlTarget { static let tool = PhoneToolDestination.ringer }
    enum Carrier: PhoneToolControlTarget { static let tool = PhoneToolDestination.carrier }
}

@available(iOS 18, *)
private struct PhoneToolControl<Target: PhoneToolControlTarget>: ControlWidget {
    private var tool: PhoneToolDestination { Target.tool }

    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: tool.kind) {
            ControlWidgetButton(action: OpenPhoneToolIntent(tool)) {
                Label(String(localized: tool.title), systemImage: tool.symbol)
            }
        }
        .displayName(tool.title)
    }
}

@available(iOS 18, *)
private struct PhoneToolSwitch<Target: PhoneToolControlTarget>: ControlWidget {
    private var tool: PhoneToolDestination { Target.tool }

    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: tool.kind, provider: Provider()) { state in
            ControlWidgetToggle(tool.title, isOn: state == true, action: SetPhoneToolIntent(tool)) { isOn in
                if state == nil {
                    Label("Unavailable", systemImage: "questionmark.circle")
                } else if isOn {
                    Label("On", systemImage: tool.symbol)
                } else {
                    Label("Off", systemImage: tool.symbol)
                }
            }
            .tint(.green)
        }
        .displayName(tool.title)
    }

    struct Provider: ControlValueProvider {
        var previewValue: Bool? { false }
        func currentValue() async throws -> Bool? { WidgetConnection.phoneValue(Target.tool) }
    }
}

@available(iOS 18, *)
private struct AndroidBatteryControl: ControlWidget {
    private let tool = PhoneToolDestination.power

    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: tool.kind, provider: Provider()) { value in
            ControlWidgetButton(action: OpenPhoneToolIntent(tool)) {
                if let value {
                    Label {
                        Text(Double(value) / 100, format: .percent.precision(.fractionLength(0)))
                    } icon: {
                        Image(systemName: tool.symbol)
                    }
                } else {
                    Label("Unavailable", systemImage: tool.symbol)
                }
            }
        }
        .displayName(tool.title)
    }

    struct Provider: ControlValueProvider {
        var previewValue: Int? { 83 }
        func currentValue() async throws -> Int? { WidgetConnection.snapshot?.batteryPercent }
    }
}

@available(iOS 18, *)
private struct SenderWiFiControl: ControlWidget {
    private let tool = PhoneToolDestination.wifi

    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: tool.kind, provider: Provider()) { enabled in
            ControlWidgetButton(action: OpenPhoneToolIntent(tool)) {
                switch enabled {
                case true?: Label("Wi-Fi On", systemImage: "wifi")
                case false?: Label("Wi-Fi Off", systemImage: "wifi.slash")
                case nil: Label("Unavailable", systemImage: "wifi.exclamationmark")
                }
            }
        }
        .displayName(tool.title)
    }

    struct Provider: ControlValueProvider {
        var previewValue: Bool? { true }
        func currentValue() async throws -> Bool? { WidgetConnection.snapshot?.wifiEnabled }
    }
}

@available(iOS 17, *)
private struct SBridgeWidgets: Widget {
    var body: some WidgetConfiguration {
        // Keep the Calls kind so widgets placed by earlier versions update in place.
        AppIntentConfiguration(kind: WidgetConnection.kind, intent: ConfigureCallsMessagesWidget.self,
                               provider: ConfigurableShortcutProvider()) { entry in
            CallsMessagesWidgetView(entry: entry)
        }
        .callsMessagesWidget()
        .contentMarginsDisabled()
    }
}

private struct LegacySBridgeWidgets: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: WidgetConnection.kind, provider: ShortcutProvider()) { entry in
            CallsMessagesWidgetView(entry: entry)
        }
        .callsMessagesWidget()
    }
}

private extension WidgetConfiguration {
    func callsMessagesWidget() -> some WidgetConfiguration {
        configurationDisplayName("Status Widget")
            .description("See SBridge status and open Calls or Messages.")
            .supportedFamilies([.systemSmall, .systemMedium, .systemLarge, .systemExtraLarge])
    }
}

enum SmallWidgetAppearance: String, AppEnum {
    case status, calls, messages

    static var typeDisplayRepresentation: TypeDisplayRepresentation = "Small Widget"
    static var caseDisplayRepresentations: [Self: DisplayRepresentation] = [
        .status: "Status",
        .calls: "Calls",
        .messages: "Messages"
    ]
}

enum HistoryPosition: String, AppEnum, CaseIterable {
    case latest, second, third, fourth, fifth

    static var typeDisplayRepresentation: TypeDisplayRepresentation = "Recent activity"
    static var caseDisplayRepresentations: [Self: DisplayRepresentation] = [
        .latest: "Latest",
        .second: "Second most recent",
        .third: "Third most recent",
        .fourth: "Fourth most recent",
        .fifth: "Fifth most recent"
    ]

    var index: Int { Self.allCases.firstIndex(of: self) ?? 0 }
}

@available(iOS 17, *)
struct ConfigureCallsMessagesWidget: WidgetConfigurationIntent {
    static var title: LocalizedStringResource = "Calls & Messages"

    @Parameter(title: "Small Widget", default: .status)
    var appearance: SmallWidgetAppearance

    @Parameter(title: "Recent activity", default: .latest)
    var historyPosition: HistoryPosition

    static var parameterSummary: some ParameterSummary {
        Switch(.widgetFamily) {
            Case(.systemSmall) { Summary("\(\.$appearance)") }
            DefaultCase { Summary("\(\.$historyPosition)") }
        }
    }
}

private struct ShortcutEntry: TimelineEntry {
    var date = Date.now
    let snapshot: WidgetConnection.Snapshot?
    var appearance = SmallWidgetAppearance.status
    var call: WidgetConnection.History.Record? = nil
    var message: WidgetConnection.History.Record? = nil
    var nextCheck: Date { date.addingTimeInterval(30 * 60) }

    static let preview = WidgetConnection.Snapshot(
        status: RelayLiveState(isConnected: true, bluetooth: .on, batteryPercent: 83,
                               internetEnabled: true, hotspotEnabled: true, wifiEnabled: true, cellularSignals: [4, 2],
                               phoneControls: .init(internet: true, mobileData: true, bluetoothTethering: false,
                                                    airplane: false, finding: false, ringer: true)),
        activity: .init(unreadMessages: 3, newCalls: 2)
    )
}

private struct ShortcutProvider: TimelineProvider {
    func placeholder(in context: Context) -> ShortcutEntry { ShortcutEntry(snapshot: ShortcutEntry.preview) }

    func getSnapshot(in context: Context, completion: @escaping (ShortcutEntry) -> Void) {
        completion(ShortcutEntry(snapshot: context.isPreview ? ShortcutEntry.preview : WidgetConnection.current))
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<ShortcutEntry>) -> Void) {
        let entry = ShortcutEntry(snapshot: WidgetConnection.current)
        completion(Timeline(entries: [entry], policy: .after(entry.nextCheck)))
    }
}

@available(iOS 17, *)
private struct ConfigurableShortcutProvider: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> ShortcutEntry { ShortcutEntry(snapshot: ShortcutEntry.preview) }

    func snapshot(for configuration: ConfigureCallsMessagesWidget, in context: Context) async -> ShortcutEntry {
        if context.isPreview {
            return ShortcutEntry(snapshot: ShortcutEntry.preview, appearance: configuration.appearance)
        }
        let timeline = await timeline(for: configuration, in: context)
        return timeline.entries[0]
    }

    func timeline(for configuration: ConfigureCallsMessagesWidget, in context: Context) async -> Timeline<ShortcutEntry> {
        var entry = ShortcutEntry(snapshot: WidgetConnection.current, appearance: configuration.appearance)
        let nextCheck = entry.nextCheck
        guard WidgetConnection.allowsPreviews(await UNUserNotificationCenter.current().notificationSettings()) else {
            return Timeline(entries: [entry], policy: .after(nextCheck))
        }
        guard let history = WidgetConnection.history else {
            return Timeline(entries: [entry], policy: .after(nextCheck))
        }
        let fallback = ShortcutEntry(date: nextCheck, snapshot: entry.snapshot, appearance: entry.appearance)
        let position = configuration.historyPosition.index
        entry.call = history.record(at: position, in: .calls)
        entry.message = history.record(at: position, in: .messages)
        guard entry.call != nil || entry.message != nil else {
            return Timeline(entries: [entry], policy: .after(nextCheck))
        }
        return Timeline(entries: [entry, fallback], policy: .atEnd)
    }
}

@available(iOS 17, *)
private struct HomeWidgetMargins: ViewModifier {
    @Environment(\.widgetFamily) private var family
    @Environment(\.widgetContentMargins) private var systemMargins

    func body(content: Content) -> some View {
        content.padding(margins)
    }

    private var margins: EdgeInsets {
        switch family {
        case .systemMedium:
            EdgeInsets(top: 10, leading: 12, bottom: 10, trailing: 12)
        case .systemLarge:
            EdgeInsets(top: min(systemMargins.top, 12), leading: systemMargins.leading,
                       bottom: min(systemMargins.bottom, 12), trailing: systemMargins.trailing)
        default:
            systemMargins
        }
    }
}

private struct CallsMessagesWidgetView: View {
    @Environment(\.widgetFamily) private var family
    @Environment(\.widgetRenderingMode) private var renderingMode
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.redactionReasons) private var redactionReasons
    let entry: ShortcutEntry

    private var singleShortcut: WidgetConnection.HistorySection? {
        guard family == .systemSmall else { return nil }
        switch entry.appearance {
        case .calls: return .calls
        case .messages: return .messages
        case .status: return nil
        }
    }

    private var isLarge: Bool { family == .systemLarge || family == .systemExtraLarge }

    private var supportsLinks: Bool {
        if #available(iOS 17, *) { return true }
        return isLarge
    }

    private var widgetTapURL: URL? {
        if #available(iOS 17, *) {
            if singleShortcut == .messages, let message = preview(for: .messages) { return messageURL(message) }
            return singleShortcut.map(destination)?.url
        }
        return (supportsLinks ? WidgetDestination.status : WidgetDestination.calls).url
    }

    var body: some View {
        Group {
            if #available(iOS 17, *) {
                content
                    .modifier(HomeWidgetMargins())
                    .containerBackground(for: .widget) { Rectangle().fill(.ultraThinMaterial) }
            } else {
                content.padding(12).background(.ultraThinMaterial)
            }
        }
        .widgetURL(widgetTapURL)
    }

    private var content: some View {
        VStack(alignment: .leading, spacing: family == .systemMedium ? 6 : 8) {
            if let state = entry.snapshot?.status, state.isConnected {
                statusLink(state)
            }
            if let shortcut = singleShortcut {
                singleTile(shortcut)
            } else if preview(for: .calls) != nil || preview(for: .messages) != nil {
                if isLarge || family == .systemSmall {
                    VStack(spacing: 8) { historyCards }
                } else {
                    HStack(spacing: 8) { historyCards }
                }
            } else {
                shortcuts
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    @ViewBuilder
    private func statusLink(_ state: RelayLiveState) -> some View {
        if supportsLinks && singleShortcut == nil {
            Link(destination: WidgetDestination.status.url) { statusIndicators(state) }
                .buttonStyle(.plain)
        } else {
            statusIndicators(state)
        }
    }

    private func statusIndicators(_ state: RelayLiveState) -> some View {
        HStack(spacing: 4) {
            ViewThatFits(in: .horizontal) {
                networkIndicators(state, compact: false).fixedSize()
                networkIndicators(state, compact: true)
            }
            Spacer(minLength: 0)
            HStack(spacing: 5) {
                if !state.signalLevels.isEmpty { RelaySignalIndicator(state: state) }
                RelayStatusBadge(state: state).compactBattery
            }
            .fixedSize()
            .layoutPriority(1)
        }
        .frame(maxWidth: .infinity)
        .environment(\.layoutDirection, .leftToRight)
    }

    private func networkIndicators(_ state: RelayLiveState, compact: Bool) -> some View {
        HStack(spacing: compact ? 2 : 5) {
            if state.wifiEnabled == true {
                Image(systemName: "wifi").accessibilityLabel("Sending Phone Wi-Fi")
            }
            if state.bluetooth == .on {
                CallTransportIcon(transport: .bluetooth)
                    .scaleEffect(compact ? 0.58 : 0.75)
                    .frame(width: compact ? 9 : 12, height: compact ? 9 : 12)
                    .accessibilityLabel("iPhone Bluetooth")
            }
            if state.hotspotEnabled == true {
                Image(systemName: "personalhotspot").accessibilityLabel("Hotspot")
            }
            if state.phoneControls?.mobileData == true {
                Image(systemName: PhoneToolDestination.mobileNetwork.symbol).accessibilityLabel("Mobile data")
            }
            if state.phoneControls?.bluetoothTethering == true {
                Image(systemName: PhoneToolDestination.bluetoothTethering.symbol).accessibilityLabel("Bluetooth tethering")
            }
            if state.internetEnabled == true {
                Image(systemName: "globe").accessibilityLabel("Internet")
            }
            if state.phoneControls?.airplane == true {
                Image(systemName: "airplane").accessibilityLabel("Airplane mode")
            }
        }
        .font(.system(size: compact ? 8 : 12, weight: .semibold))
        .symbolRenderingMode(.monochrome)
    }

    @ViewBuilder
    private var shortcuts: some View {
        if supportsLinks {
            HStack(spacing: 8) {
                shortcutLink(.calls)
                shortcutLink(.messages)
            }
        } else {
            shortcutTile(.calls, iconSize: 27)
        }
    }

    private func title(_ section: WidgetConnection.HistorySection) -> LocalizedStringKey {
        section == .calls ? "Calls" : "Messages"
    }

    private func symbol(_ section: WidgetConnection.HistorySection) -> String {
        section == .calls ? "phone.fill" : "message.fill"
    }

    private func iconTint(_ section: WidgetConnection.HistorySection) -> Color {
        guard renderingMode == .fullColor else { return .primary }
        switch (section, colorScheme) {
        case (.calls, .dark): return Color(red: 101.0 / 255, green: 151.0 / 255, blue: 1)
        case (.calls, _): return Color(red: 32.0 / 255, green: 88.0 / 255, blue: 206.0 / 255)
        case (.messages, .dark): return Color(red: 81.0 / 255, green: 177.0 / 255, blue: 105.0 / 255)
        case (.messages, _): return Color(red: 9.0 / 255, green: 119.0 / 255, blue: 44.0 / 255)
        }
    }

    private func destination(_ section: WidgetConnection.HistorySection) -> WidgetDestination {
        section == .calls ? .calls : .messages
    }

    private func shortcutLink(_ shortcut: WidgetConnection.HistorySection) -> some View {
        Link(destination: destination(shortcut).url) {
            shortcutTile(shortcut, iconSize: family == .systemSmall ? 26 : 34)
        }
    }

    private func shortcutTile(_ shortcut: WidgetConnection.HistorySection, iconSize: CGFloat) -> some View {
        let shape = RoundedRectangle(cornerRadius: 18)
        let fullColor = renderingMode == .fullColor
        let fill = shortcut == .calls
            ? Color(red: 32.0 / 255, green: 88.0 / 255, blue: 206.0 / 255)
            : Color(red: 9.0 / 255, green: 119.0 / 255, blue: 44.0 / 255)
        return VStack(spacing: 6) {
            Image(systemName: symbol(shortcut))
                .symbolRenderingMode(.monochrome)
                .font(.system(size: iconSize, weight: .semibold))
            if family != .systemSmall {
                Text(title(shortcut))
                    .font(.subheadline.weight(.semibold))
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
            }
        }
        .foregroundStyle(fullColor ? Color.white : Color.primary)
        .padding(.horizontal, 4)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(fullColor ? fill : Color.primary.opacity(0.10), in: shape)
        .contentShape(shape)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(title(shortcut)))
    }

    private func preview(for section: WidgetConnection.HistorySection) -> WidgetConnection.History.Record? {
        guard !redactionReasons.contains(.privacy) else { return nil }
        return section == .calls ? entry.call : entry.message
    }

    @ViewBuilder
    private func singleTile(_ shortcut: WidgetConnection.HistorySection) -> some View {
        if let record = preview(for: shortcut) { previewCard(record, section: shortcut).privacySensitive() }
        else { shortcutTile(shortcut, iconSize: 44) }
    }

    @ViewBuilder
    private var historyCards: some View {
        if let call = preview(for: .calls) {
            if family == .systemSmall {
                Link(destination: WidgetDestination.calls.url) { previewCard(call, section: .calls) }.privacySensitive()
            } else {
                callCard(call).privacySensitive()
            }
        } else {
            shortcutLink(.calls)
        }
        if let message = preview(for: .messages) {
            Link(destination: messageURL(message)) { previewCard(message, section: .messages) }.privacySensitive()
        } else {
            shortcutLink(.messages)
        }
    }

    private func messageURL(_ message: WidgetConnection.History.Record) -> URL {
        WidgetConnection.HistoryAction(kind: .message, section: .messages, token: message.token).url
    }

    private func previewCard(_ record: WidgetConnection.History.Record, section: WidgetConnection.HistorySection) -> some View {
        card {
            recordSummary(record,
                          detail: section == .messages ? Text(verbatim: record.detail) : Text(LocalizedStringKey(record.detail)),
                          section: section)
        }
    }

    private func callCard(_ record: WidgetConnection.History.Record) -> some View {
        card {
            HStack(spacing: isLarge ? 12 : 6) {
                Link(destination: WidgetDestination.calls.url) {
                    recordSummary(record, detail: Text(LocalizedStringKey(record.detail)), section: .calls)
                        .contentShape(Rectangle())
                }
                VStack(spacing: 4) {
                    callAction(.calls, record: record)
                    callAction(.messages, record: record)
                }
            }
        }
        .frame(minHeight: isLarge ? 106 : nil)
    }

    private func card<Content: View>(@ViewBuilder content: () -> Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: isLarge ? 20 : 16)
        return content()
            .padding(.horizontal, 8)
            .padding(.vertical, isLarge ? 7 : 4)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
            .foregroundStyle(.primary)
            .background(Color.primary.opacity(0.06), in: shape)
            .contentShape(shape)
    }

    private func recordSummary(_ record: WidgetConnection.History.Record, detail: Text,
                               section: WidgetConnection.HistorySection) -> some View {
        HStack(spacing: 10) {
            if isLarge {
                Image(systemName: section == .calls ? "person.crop.circle" : "bubble.left.fill")
                    .font(.system(size: 25, weight: .medium))
                    .foregroundStyle(iconTint(section))
                    .accessibilityHidden(true)
            }
            VStack(alignment: .leading, spacing: 3) {
                Text(verbatim: record.title)
                    .font(isLarge ? .headline : .caption.weight(.semibold))
                    .lineLimit(1)
                    .layoutPriority(1)
                detail
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(isLarge ? 3 : 2)
                if family != .systemSmall || singleShortcut != nil {
                    Text(record.date, style: .relative)
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }

    private func callAction(_ section: WidgetConnection.HistorySection, record: WidgetConnection.History.Record) -> some View {
        let isCall = section == .calls
        let direct = isCall ? record.canCall : record.canMessage
        let action = WidgetConnection.HistoryAction(kind: isCall ? .call : .message, section: .calls, token: record.token)
        let label: LocalizedStringKey = direct ? (isCall ? "Call" : "Message") : title(section)
        let size: CGFloat = isLarge ? 44 : 28
        return historyButton(direct ? action : nil, fallback: destination(section)) {
            Image(systemName: symbol(section))
                .symbolRenderingMode(.monochrome)
                .font(.system(size: isLarge ? 19 : 12, weight: .semibold))
                .foregroundStyle(iconTint(section))
                .frame(width: size, height: size)
                .background(Color.primary.opacity(0.12), in: Circle())
                .contentShape(Rectangle())
        }
        .accessibilityLabel(Text(label))
    }

    @ViewBuilder
    private func historyButton<Label: View>(_ action: WidgetConnection.HistoryAction?, fallback: WidgetDestination,
                                           @ViewBuilder label: () -> Label) -> some View {
        if #available(iOS 17, *), let action, action.kind == .call {
            Button(intent: OpenWidgetHistoryIntent(action), label: label)
                .buttonStyle(.plain)
        } else {
            Link(destination: action?.url ?? fallback.url, label: label)
        }
    }
}

@available(iOS 18, *)
private struct SBridgeHotspotControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: WidgetConnection.hotspotControlKind, provider: Provider()) { state in
            ControlWidgetToggle("Hotspot", isOn: state == .on, action: SetSBridgeHotspotIntent()) { isOn in
                if state == .unknown {
                    Label("Unavailable", systemImage: "questionmark.circle")
                } else {
                    Label(isOn ? "On" : "Off", systemImage: PhoneToolDestination.hotspotSymbol(enabled: isOn))
                }
            }
            .tint(.green)
        }
        .displayName("Hotspot")
        .description("Turn the paired Android hotspot on or off.")
    }

    enum State {
        case on, off, unknown
    }

    struct Provider: ControlValueProvider {
        var previewValue: State { .off }

        func currentValue() async throws -> State {
            switch WidgetConnection.snapshot?.hotspotEnabled {
            case true?: .on
            case false?: .off
            case nil: .unknown
            }
        }
    }
}
