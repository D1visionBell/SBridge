import AuthenticationServices
import SwiftUI

final class CredentialProviderViewController: ASCredentialProviderViewController {
    @available(iOS 17.0, *)
    override func provideCredentialWithoutUserInteraction(for credentialRequest: any ASCredentialRequest) {
        let identity = credentialRequest.credentialIdentity
        guard #available(iOS 18.0, *), credentialRequest.type == .oneTimeCode, let id = identity.recordIdentifier,
              let domain = domain(of: identity.serviceIdentifier),
              let entry = RelayPasscodeStore.current().first(where: { $0.domain == domain }),
              id == domain || id == entry.id else {
            cancel(.credentialIdentityNotFound)
            return
        }
        complete(entry)
    }

    @available(iOS 17.0, *)
    override func prepareInterfaceToProvideCredential(for credentialRequest: any ASCredentialRequest) {
        provideCredentialWithoutUserInteraction(for: credentialRequest)
    }

    @available(iOS 18.0, *)
    override func prepareOneTimeCodeCredentialList(for serviceIdentifiers: [ASCredentialServiceIdentifier]) {
        let domains = Set(serviceIdentifiers.compactMap(domain))
        let controller = UIHostingController(rootView: NavigationStack {
            // A replacement SMS can arrive or expire while this picker is visible.
            TimelineView(.periodic(from: .now, by: 2)) { _ in
                let entries = RelayPasscodeStore.current().filter { entry in
                    guard let domain = entry.domain else { return true }
                    return domains.contains(domain)
                }
                List {
                    ForEach(entries) { entry in
                        Button {
                            guard let current = RelayPasscodeStore.current().first(where: { $0.matchesSelection(entry) }) else {
                                self.cancel(.credentialIdentityNotFound)
                                return
                            }
                            self.complete(current)
                        } label: {
                            // Masked: the fill action re-reads the store, so the picker
                            // only needs sender/domain plus the last two characters.
                            LabeledContent(entry.domain ?? entry.sender, value: Self.masked(entry.code))
                                .monospacedDigit()
                        }
                    }
                }
                .overlay {
                    if entries.isEmpty { Text(verbatim: Self.text("No Recent Codes")).foregroundStyle(.secondary) }
                }
            }
            .navigationTitle(Self.text("SMS Verification Codes"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button { self.cancel(.userCanceled) } label: { Text(verbatim: Self.text("Cancel")) }
                }
            }
        })
        addChild(controller)
        controller.view.frame = view.bounds
        controller.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(controller.view)
        controller.didMove(toParent: self)
    }

    private static func masked(_ code: String) -> String {
        code.count > 2 ? "••\(code.suffix(2))" : "••"
    }

    /// The main Localizable.xcstrings is already in this extension's Resources, so
    /// its fa/en strings are in this bundle. Language follows the in-app choice in
    /// App Group defaults when set, else the system preferred language.
    private static func text(_ key: String) -> String {
        let candidates = RelayPasscodeStore.groupIdentifiers(
            bundleID: Bundle.main.bundleIdentifier,
            configured: Bundle.main.object(forInfoDictionaryKey: "SBridgeWidgetGroup") as? String,
            altGroups: Bundle.main.object(forInfoDictionaryKey: "ALTAppGroups") as? [String] ?? [])
        var language: String?
        for group in candidates
        where FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group) != nil {
            if let stored = UserDefaults(suiteName: group)?.string(forKey: "sbridge.language"),
               stored == "fa" || stored == "en" {
                language = stored
                break
            }
        }
        let resolved = language
            ?? (Locale.preferredLanguages.first?.hasPrefix("fa") == true ? "fa" : "en")
        let bundle = Bundle.main.url(forResource: resolved, withExtension: "lproj")
            .flatMap { Bundle(url: $0) }
        return bundle?.localizedString(forKey: key, value: key, table: nil) ?? key
    }

    private func domain(of service: ASCredentialServiceIdentifier) -> String? {
        if service.type == .domain { return service.identifier.lowercased() }
        return URL(string: service.identifier)?.host?.lowercased()
    }

    @available(iOS 18.0, *)
    private func complete(_ entry: RelayPasscode) {
        extensionContext.completeOneTimeCodeRequest(using: ASOneTimeCodeCredential(code: entry.code), completionHandler: nil)
    }

    private func cancel(_ code: ASExtensionError.Code) {
        extensionContext.cancelRequest(withError: NSError(domain: ASExtensionErrorDomain, code: code.rawValue))
    }
}
