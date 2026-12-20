import CarPlay
import Combine
import Intents
import UIKit
import os

@MainActor
final class CarPlaySceneDelegate: UIResponder, CPTemplateApplicationSceneDelegate {
    private struct Row: Equatable {
        let name: String
        let number: String
    }

    private struct Content: Equatable {
        var issue: String? = nil
        var favorites: [Row] = []
        var recents: [Row] = []
    }

    private let relay = RelayController.shared
    private let logger = Logger(subsystem: "app.sbridge.ios", category: "CarPlay")
    private weak var controller: CPInterfaceController?
    private var list: CPListTemplate?
    private var content: Content?
    private var observation: AnyCancellable?
    private var voiceCall: Task<Void, Never>?

    func templateApplicationScene(_ scene: CPTemplateApplicationScene, didConnect interfaceController: CPInterfaceController) {
        controller = interfaceController
        logger.notice("CarPlay scene connected")
        // CarPlay connecting is a wake-up worth using: kick the Bluetooth link now rather
        // than waiting for the phone app to be foregrounded.
        relay.becameActive()
        let initial = currentContent()
        content = initial
        let root = CPListTemplate(title: "SBridge", sections: sections(for: initial))
        list = root
        interfaceController.setRootTemplate(root, animated: false) { [weak self] success, error in
            if !success {
                self?.logger.error("CarPlay root template failed: \(error?.localizedDescription ?? "unknown", privacy: .public)")
            }
        }
        observation = relay.objectWillChange.sink { [weak self] in
            Task { @MainActor in self?.refresh() }
        }
    }

    func templateApplicationScene(_ scene: CPTemplateApplicationScene, didDisconnectInterfaceController interfaceController: CPInterfaceController) {
        guard controller === interfaceController else { return }
        logger.notice("CarPlay scene disconnected")
        voiceCall?.cancel()
        voiceCall = nil
        observation = nil
        list = nil
        content = nil
        controller = nil
    }

    func scene(_ scene: UIScene, willConnectTo session: UISceneSession, options: UIScene.ConnectionOptions) {
        for activity in options.userActivities { handleCallActivity(activity) }
    }

    func scene(_ scene: UIScene, continue userActivity: NSUserActivity) {
        handleCallActivity(userActivity)
    }

    private func handleCallActivity(_ activity: NSUserActivity) {
        guard let intent = activity.interaction?.intent as? INStartCallIntent,
              intent.callCapability != .videoCall, intent.destinationType != .voicemail,
              intent.destinationType != .emergency else { return }
        let contacts = intent.contacts?.isEmpty == false ? intent.contacts : intent.callRecordToCallBack?.participants
        guard contacts?.count == 1, let handle = contacts?.first?.personHandle, handle.type == .phoneNumber,
              let raw = handle.value, let number = DialLink.number(from: raw) else { return }
        // Explicit user intent: end any LAN promotion grace instead of
        // spending the wait below inside it.
        relay.refreshLanControl()
        voiceCall?.cancel()
        voiceCall = Task { @MainActor [weak self] in
            let deadline = ContinuousClock.now + .seconds(12)
            while let self, !Task.isCancelled {
                if controller != nil, relay.status == .connected, relay.receivedCapabilities, !relay.awaitingSIMStatus {
                    placeCall(number)
                    return
                }
                if ContinuousClock.now >= deadline {
                    if let controller { show("Connect to your Android to make calls.", on: controller) }
                    return
                }
                try? await Task.sleep(for: .milliseconds(200))
            }
        }
    }

    private var callIssue: String? {
        if relay.status != .connected { return "Connect to your Android to make calls." }
        if !relay.receivedCapabilities { return "Waiting for your Android to connect" }
        // No canDial gate: it is advisory, dial() attempts through CallKit
        // and Android accepts or replies call_error.
        if relay.phoneCall != nil || relay.activeCall != nil || relay.hasPendingDial { return "Finish your current call first." }
        if relay.awaitingSIMStatus { return "Waiting for your Android to connect" }
        if relay.audioMode != .twoWay { return "Enable Two-way Call Audio in SBridge on the Android phone to make calls." }
        if RelayMicrophonePermission.current != .granted { return RelayController.outgoingMicrophoneRequired }
        return nil
    }

    private func currentContent() -> Content {
        if let issue = callIssue { return Content(issue: issue) }
        let limit = CPListTemplate.maximumItemCount
        let country = relay.data.smsLocal?.senderCountry
        var seen = Set<String>()
        var favorites: [Row] = []
        for contact in relay.data.visibleContacts where relay.data.isFavorite(contact) {
            for raw in contact.numbers where favorites.count < min(8, limit) {
                guard let number = DialLink.number(from: raw), seen.insert(DialLink.addressKey(number, country: country)).inserted else { continue }
                favorites.append(Row(name: contact.name, number: number))
            }
        }
        var recents: [Row] = []
        for call in relay.data.recentCalls where call.state == .ended && call.simulated != true {
            if favorites.count + recents.count == limit { break }
            guard let number = DialLink.number(from: call.address), seen.insert(DialLink.addressKey(number, country: country)).inserted else { continue }
            recents.append(Row(name: relay.name(for: call.address), number: number))
        }
        return Content(favorites: favorites, recents: recents)
    }

    private func refresh() {
        guard let list else { return }
        let next = currentContent()
        guard next != content else { return }
        content = next
        list.updateSections(sections(for: next))
    }

    private func sections(for content: Content) -> [CPListSection] {
        if let issue = content.issue { return statusSection(issue) }
        var sections: [CPListSection] = []
        for (title, rows) in [("Favorites", content.favorites), ("Recents", content.recents)] where !rows.isEmpty {
            let items = rows.map { row in
                let name = row.name.isEmpty ? row.number : row.name
                let item = CPListItem(text: name, detailText: name == row.number ? nil : row.number)
                item.handler = { [weak self] _, complete in
                    self?.placeCall(row.number)
                    complete()
                }
                return item
            }
            sections.append(CPListSection(items: items, header: sbText(title), sectionIndexTitle: nil))
        }
        return sections.isEmpty ? statusSection("No Calls") : sections
    }

    private func statusSection(_ message: String) -> [CPListSection] {
        let item = CPListItem(text: sbText(message), detailText: nil)
        item.isEnabled = false
        return [CPListSection(items: [item])]
    }

    private func placeCall(_ number: String, sim: Int? = nil) {
        guard let controller else { return }
        if let issue = callIssue { show(issue, on: controller); return }
        if let sim, relay.senderStatus?.sim_routes?.available(calls: true).contains(where: { $0.id == sim }) != true {
            show("SIM unavailable", on: controller)
            return
        }
        if sim == nil, let routes = relay.senderStatus?.sim_routes {
            let alwaysAsk = UserDefaults.standard.bool(forKey: RelaySIMRoutes.alwaysAskPreference)
            if routes.requiresCallChoice(alwaysAsk: alwaysAsk) {
                let items = routes.available(calls: true).map { line in
                    let item = CPListItem(text: line.label, detailText: nil)
                    item.handler = { [weak self, weak controller] _, complete in
                        controller?.popTemplate(animated: true, completion: nil)
                        self?.placeCall(number, sim: line.id)
                        complete()
                    }
                    return item
                }
                let picker = CPListTemplate(title: sbText("Choose SIM"), sections: [CPListSection(items: items)])
                controller.pushTemplate(picker, animated: true, completion: nil)
                return
            }
            guard routes.canUseCallDefault else {
                show("Set the default calling SIM in Settings on the Android phone.", on: controller)
                return
            }
        }
        relay.dial(number, sim: sim, prefersSystemUI: true)
    }

    private func show(_ message: String, on controller: CPInterfaceController) {
        let dismiss = CPAlertAction(title: sbText("OK"), style: .default) { [weak controller] _ in
            guard let controller, controller.presentedTemplate != nil else { return }
            controller.dismissTemplate(animated: true, completion: nil)
        }
        let alert = CPAlertTemplate(titleVariants: [sbText(message)], actions: [dismiss])
        // CarPlay presents one modal template at a time. Replace an older alert instead of failing silently.
        if controller.presentedTemplate != nil {
            controller.dismissTemplate(animated: false) { [weak controller] _, _ in
                Task { @MainActor in controller?.presentTemplate(alert, animated: true, completion: nil) }
            }
        } else {
            controller.presentTemplate(alert, animated: true, completion: nil)
        }
    }
}
