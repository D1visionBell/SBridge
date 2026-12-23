import SwiftUI

enum SBridgeLanguage: String, CaseIterable {
    // Persian first: SBridge is Persian-first, and the picker lists it first.
    case fa, en

    static let preference = "sbridge.language"

    /// Language for a fresh install with no stored preference: Persian.
    /// A stored choice always wins, so existing installs are unaffected.
    static var defaultLanguage: Self { .fa }

    /// App Group defaults, so the widget and AutoFill extensions follow the in-app
    /// language choice instead of the system language. Nil when the signed build has
    /// no App Group entitlement (the container check proves the group is usable);
    /// callers then fall back to standard defaults. A legacy standard-defaults value
    /// is migrated into the suite the first time this is touched, which is before any
    /// `@AppStorage(..., store: sharedDefaults)` reads it.
    static let sharedDefaults: UserDefaults? = {
        let bundle = Bundle.main
        var appID = bundle.bundleIdentifier
        for suffix in [".widgets", ".autofill"] where appID?.hasSuffix(suffix) == true {
            appID = appID.map { String($0.dropLast(suffix.count)) }
        }
        let derived = appID.map { "group.\($0)" }
        let configured = bundle.object(forInfoDictionaryKey: "SBridgeWidgetGroup") as? String
        // ALTAppGroups (written by AltStore/SideStore at re-sign time) names
        // the group actually provisioned; it outranks the derived/configured
        // guesses, and the container check below still verifies usability.
        let altGroups = bundle.object(forInfoDictionaryKey: "ALTAppGroups") as? [String] ?? []
        var seen = Set<String>()
        let candidates = (altGroups + [derived, configured].compactMap { $0 })
            .filter { seen.insert($0).inserted }
        guard let group = candidates.first(where: {
                  FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: $0) != nil
              }),
              let defaults = UserDefaults(suiteName: group) else { return nil }
        if defaults.string(forKey: preference) == nil,
           let legacy = UserDefaults.standard.string(forKey: preference) {
            defaults.set(legacy, forKey: preference)
        }
        return defaults
    }()

    static var current: Self {
        let stored = sharedDefaults?.string(forKey: preference)
            ?? UserDefaults.standard.string(forKey: preference)
        return stored.flatMap(Self.init(rawValue:)) ?? defaultLanguage
    }

    var name: String {
        switch self {
        case .en: "English"
        case .fa: "فارسی"
        }
    }

    /// Persian dates are Jalali, pinned explicitly: a bare "fa" locale leaves the
    /// calendar to system defaults. `bundle` still keys off `rawValue` ("fa.lproj").
    var locale: Locale {
        self == .fa ? Locale(identifier: "fa_IR@calendar=persian") : Locale(identifier: rawValue)
    }

    var direction: LayoutDirection { self == .fa ? .rightToLeft : .leftToRight }

    var bundle: Bundle? {
        Bundle.main.url(forResource: rawValue, withExtension: "lproj").flatMap { Bundle(url: $0) }
    }
}

func sbText(_ key: String, _ arguments: CVarArg...) -> String {
    guard !key.isEmpty else { return "" }
    let language = SBridgeLanguage.current
    let format = language.bundle?.localizedString(forKey: key, value: key, table: nil) ?? key
    return arguments.isEmpty ? format : String(format: format, locale: language.locale, arguments: arguments)
}

func receiverText(_ key: String) -> String {
    SBridgeLanguage.current.bundle?.localizedString(forKey: key, value: key, table: "ReceiverFeatures") ?? key
}

func senderHealthText(_ key: String, _ arguments: CVarArg...) -> String {
    let language = SBridgeLanguage.current
    let format = language.bundle?.localizedString(forKey: key, value: key, table: "SenderHealth") ?? key
    return arguments.isEmpty ? format : String(format: format, locale: language.locale, arguments: arguments)
}

enum SBridgeAppearance: String, CaseIterable {
    case system = "System", light = "Light", dark = "Dark"

    static let preference = "sbridge.appearance"

    var colorScheme: ColorScheme? {
        switch self {
        case .system: nil
        case .light: .light
        case .dark: .dark
        }
    }
}

struct SBridgeAppearancePicker: View {
    @AppStorage(SBridgeAppearance.preference) private var appearance = SBridgeAppearance.system

    var body: some View {
        Picker(selection: $appearance) {
            ForEach(SBridgeAppearance.allCases, id: \.self) { choice in
                Text(LocalizedStringKey(choice.rawValue)).tag(choice)
            }
        } label: {
            Label("Appearance", systemImage: "circle.lefthalf.filled")
        }
    }
}

struct SBridgeLanguagePicker: View {
    @AppStorage(SBridgeLanguage.preference, store: SBridgeLanguage.sharedDefaults) private var language = SBridgeLanguage.defaultLanguage

    var body: some View {
        Picker(selection: $language) {
            ForEach(SBridgeLanguage.allCases, id: \.self) { choice in
                Text(verbatim: choice.name).tag(choice)
            }
        } label: {
            Label("Language", systemImage: "globe")
        }
    }
}
