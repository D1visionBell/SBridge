import AppIntents

struct SenderControlError: Error, CustomLocalizedStringResourceConvertible {
    let localizedStringResource: LocalizedStringResource
}

// The app process owns the Bluetooth session and updates the relay Live Activity.
@available(iOS 18, *)
struct SetSBridgeHotspotIntent: SetValueIntent, LiveActivityIntent {
    static let title: LocalizedStringResource = "Hotspot"
    static let openAppWhenRun = false
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresLocalDeviceAuthentication
    @available(iOS 26, *) static var supportedModes: IntentModes { .background }

    @Parameter(title: "On")
    var value: Bool

    @MainActor
    func perform() async throws -> some IntentResult {
        try await updateHotspot()
        return .result()
    }

    @MainActor
    private func updateHotspot() async throws {
        #if SBRIDGE_WIDGET
        throw SenderControlError(localizedStringResource: "This action is unavailable on the Android phone.")
        #else
        try await RelayController.shared.setPhoneToolFromControl(.hotspot, enabled: value)
        #endif
    }
}

@available(iOS 18, *)
struct SetPhoneToolIntent: SetValueIntent, LiveActivityIntent {
    static let title: LocalizedStringResource = "Set Android phone control"
    static let openAppWhenRun = false
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresLocalDeviceAuthentication
    @available(iOS 26, *) static var supportedModes: IntentModes { .background }

    @Parameter(title: "On")
    var value: Bool

    @Parameter(title: "Phone tool")
    var tool: String

    init() {}
    init(_ destination: PhoneToolDestination) {
        tool = destination.rawValue
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        try await updatePhoneTool()
        return .result()
    }

    @MainActor
    private func updatePhoneTool() async throws {
        #if SBRIDGE_WIDGET
        throw SenderControlError(localizedStringResource: "This action is unavailable on the Android phone.")
        #else
        guard let destination = PhoneToolDestination(rawValue: tool) else {
            throw SenderControlError(localizedStringResource: "This action is unavailable on the Android phone.")
        }
        try await RelayController.shared.setPhoneToolFromControl(destination, enabled: value)
        #endif
    }
}

@available(iOS 18, *)
struct OpenPhoneToolIntent: AppIntent {
    static let title: LocalizedStringResource = "Open Phone Tools"
    static let openAppWhenRun = true
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresLocalDeviceAuthentication
    @available(iOS 26, *) static var supportedModes: IntentModes { .foreground(.immediate) }

    @Parameter(title: "Phone tool")
    var tool: String

    init() {}
    init(_ destination: PhoneToolDestination) {
        tool = destination.rawValue
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        #if !SBRIDGE_WIDGET
        if let destination = PhoneToolDestination(rawValue: tool) {
            RelayController.shared.phoneToolDestination = destination
        }
        #endif
        return .result()
    }
}

@available(iOS 17, *)
struct OpenWidgetHistoryIntent: AppIntent {
    static let title: LocalizedStringResource = "Calls & Messages"
    static let isDiscoverable = false
    static let openAppWhenRun = true
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresLocalDeviceAuthentication
    @available(iOS 26, *) static var supportedModes: IntentModes { .foreground(.immediate) }

    @Parameter(title: "Action") var kind: String
    @Parameter(title: "History") var section: String
    @Parameter(title: "Item") var token: String

    init() {}
    init(_ action: WidgetConnection.HistoryAction) {
        kind = action.kind.rawValue
        section = action.section.rawValue
        token = action.token
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        #if !SBRIDGE_WIDGET
        if let action = WidgetConnection.HistoryAction(kind: kind, section: section, token: token) {
            RelayController.shared.widgetHistoryIntent = action
        }
        #endif
        return .result()
    }
}
