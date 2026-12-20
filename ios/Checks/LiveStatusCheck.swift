import Foundation

@main
enum LiveStatusCheck {
    static func main() throws {
        let controls = RelayLiveState.PhoneControls(internet: false, mobileData: true, bluetoothTethering: false,
                                                    airplane: false, finding: true, ringer: nil)
        let connected = RelayLiveState(isConnected: true, bluetooth: .on, batteryPercent: 83,
                                       internetEnabled: false, hotspotEnabled: true, wifiEnabled: true,
                                       cellularSignals: [4, 0, nil, -1, 5], phoneControls: controls, callTransport: .wifi)
        precondition(connected.batteryPercent == 83 && connected.internetEnabled == false && connected.hotspotEnabled == true)
        precondition(connected.showsHotspot && connected.signalLevels == [4, 0, nil, nil, nil])

        let first = RelayLiveState.RadioLine(label: "SIM 1 · Private 987", signal: 4, networkType: 20, isDataLine: true)
        let second = RelayLiveState.RadioLine(label: "سیم‌کارت ۲ · 123", signal: 0, networkType: 13, isDataLine: false)
        let missing = RelayLiveState.RadioLine(label: "", signal: 6, networkType: 99, isDataLine: false)
        precondition(first.slot == 1 && first.network == "5G" && first.isDataLine)
        precondition(second.slot == 2 && second.level == 0 && second.network == "4G")
        precondition(missing.level == nil && missing.network == nil && missing.slot == nil)
        func radioStatus(_ lines: [RelayLiveState.RadioLine], online: Bool = true) -> RelayLiveState {
            RelayLiveState(isConnected: online, bluetooth: .on, batteryPercent: 70, internetEnabled: true,
                           hotspotEnabled: false, radioLines: lines)
        }
        let dual = radioStatus([first, second])
        precondition(dual.signalLevels == [4, 0] && dual.visibleLines == [first, second])
        precondition(radioStatus([second]).visibleLines.first?.slot == 2)
        precondition(radioStatus([first, second], online: false).visibleLines.isEmpty)
        precondition(radioStatus(Array(repeating: first, count: 10)).visibleLines.count == 8)
        let encoded = try JSONEncoder().encode(dual)
        precondition(!String(decoding: encoded, as: UTF8.self).contains("Private"))
        let roundTrip = try JSONDecoder().decode(RelayLiveState.self, from: encoded)
        precondition(roundTrip == dual)
        let changedData = RelayLiveState.RadioLine(label: "SIM 1", signal: 4, networkType: 20, isDataLine: false)
        precondition(WidgetConnection.Snapshot(status: radioStatus([changedData, second]))
            .needsWidgetReload(since: .init(status: dual)))
        precondition(connected.visibleLines[1].level == 0 && connected.visibleLines[2].level == nil)
        let aggregate = RelayLiveState(isConnected: true, bluetooth: .on, batteryPercent: nil,
                                       internetEnabled: nil, hotspotEnabled: nil, cellularSignals: [3])
        precondition(aggregate.visibleLines.first?.slot == nil && aggregate.visibleLines.first?.level == 3)

        let disconnected = RelayLiveState(isConnected: false, bluetooth: .off, batteryPercent: 83,
                                          internetEnabled: true, hotspotEnabled: true, wifiEnabled: true,
                                          cellularSignals: [4, 2], phoneControls: controls, callTransport: .bluetooth)
        precondition(disconnected.batteryPercent == nil && disconnected.internetEnabled == nil && disconnected.hotspotEnabled == nil)
        precondition(disconnected.phoneControls == nil)
        precondition(disconnected.wifiEnabled == nil)
        precondition(disconnected.callTransport == nil)
        precondition(disconnected.bluetooth == .off)
        precondition(!disconnected.showsHotspot && disconnected.signalLevels.isEmpty)

        let unreported = RelayLiveState(isConnected: true, bluetooth: .on, batteryPercent: 83,
                                        internetEnabled: nil, hotspotEnabled: nil)
        precondition(unreported.internetEnabled == nil && unreported.hotspotEnabled == nil)
        precondition(!unreported.showsHotspot && unreported.signalLevels.isEmpty)
        let hotspotOff = RelayLiveState(isConnected: true, bluetooth: .on, batteryPercent: 100,
                                        internetEnabled: true, hotspotEnabled: false, cellularSignals: [2, 1])
        precondition(!hotspotOff.showsHotspot && hotspotOff.signalLevels == [2, 1])
        precondition(hotspotOff.batteryPercent == 100)
        let previousBuild = Data(#"{"isConnected":true,"bluetooth":"on","batteryPercent":83,"internetEnabled":true}"#.utf8)
        let restored = try JSONDecoder().decode(RelayLiveState.self, from: previousBuild)
        precondition(restored.batteryPercent == 83 && restored.hotspotEnabled == nil && restored.phoneControls == nil)
        precondition(restored.callTransport == nil && restored.controlTransport == nil)
        let lanControl = RelayLiveState(isConnected: true, bluetooth: .off, controlTransport: .wifi,
                                        batteryPercent: 83, internetEnabled: true, hotspotEnabled: false)
        precondition(lanControl.controlTransport == .wifi)
        let lanRoundTrip = try JSONDecoder().decode(RelayLiveState.self, from: JSONEncoder().encode(lanControl))
        precondition(lanRoundTrip == lanControl)
        precondition(RelayLiveState(isConnected: false, bluetooth: .off, controlTransport: .wifi,
                                    batteryPercent: nil, internetEnabled: nil,
                                    hotspotEnabled: nil).controlTransport == nil)
        precondition(restored.wifiEnabled == nil)
        precondition(!restored.showsHotspot && restored.signalLevels.isEmpty)
        let decoded = try JSONDecoder().decode(RelayLiveState.self, from: JSONEncoder().encode(connected))
        precondition(decoded == connected && decoded.phoneControls == controls && decoded.callTransport == .wifi)
        precondition(RelayLiveState.CallTransport.wifi.canReplaceWiFi(after: .zero))
        precondition(RelayLiveState.CallTransport.bluetooth.canReplaceWiFi(after: nil))
        precondition(!RelayLiveState.CallTransport.bluetooth.canReplaceWiFi(after: .milliseconds(349)))
        precondition(RelayLiveState.CallTransport.bluetooth.canReplaceWiFi(after: .milliseconds(350)))

        let legacySnapshot = try WidgetConnection.Snapshot.decode(previousBuild)
        precondition(legacySnapshot.status == restored && legacySnapshot.activity == .init())
        let snapshot = WidgetConnection.Snapshot(status: connected, activity: .init(unreadMessages: 3, newCalls: 2))
        let reloaded = try WidgetConnection.Snapshot.decode(JSONEncoder().encode(snapshot))
        precondition(reloaded == snapshot && !snapshot.needsWidgetReload(since: reloaded))
        let wifiOff = RelayLiveState(isConnected: true, bluetooth: .on, batteryPercent: 83,
                                     internetEnabled: false, hotspotEnabled: true, wifiEnabled: false,
                                     cellularSignals: [4, 0, nil, -1, 5], phoneControls: controls, callTransport: .wifi)
        let wifiOffSnapshot = WidgetConnection.Snapshot(status: wifiOff, activity: snapshot.activity)
        precondition(reloaded.status.wifiEnabled == true && wifiOffSnapshot.status.wifiEnabled == false)
        precondition(wifiOffSnapshot.needsWidgetReload(since: snapshot))
        precondition(snapshot.needsWidgetReload(since: wifiOffSnapshot))
        let bluetoothOff = RelayLiveState(isConnected: true, bluetooth: .off, batteryPercent: 83,
                                          internetEnabled: false, hotspotEnabled: true, wifiEnabled: true,
                                          cellularSignals: [4, 0, nil, -1, 5], phoneControls: controls, callTransport: .wifi)
        precondition(snapshot.needsWidgetReload(since: .init(status: bluetoothOff, activity: snapshot.activity)))
        var pairedSnapshot = snapshot
        pairedSnapshot.pairingID = "paired-android"
        pairedSnapshot.lastPhoneValues = ["hotspot": true]
        precondition(pairedSnapshot.phoneValue("hotspot", current: nil) == nil)
        precondition(pairedSnapshot.needsWidgetReload(since: snapshot))
        let packedSnapshot = try WidgetConnection.Snapshot.decode(JSONEncoder().encode(pairedSnapshot))
        precondition(packedSnapshot == pairedSnapshot)

        var savedStatus = WidgetConnection.Snapshot(status: disconnected, pairingID: "paired-android",
                                                    lastPhoneValues: ["mobileNetwork": true])
        precondition(savedStatus.phoneValue("mobileNetwork", current: nil) == true)
        precondition(savedStatus.phoneValue("mobileNetwork", current: false) == false)
        let previous = savedStatus
        savedStatus.lastPhoneValues = ["mobileNetwork": false]
        precondition(savedStatus.needsWidgetReload(since: previous))
        savedStatus.pairingID = nil
        precondition(savedStatus.phoneValue("mobileNetwork", current: nil) == nil)
        precondition(snapshot.needsWidgetReload(since: .init(status: connected)))
        let weakerSignal = RelayLiveState(isConnected: true, bluetooth: .on, batteryPercent: 83,
                                          internetEnabled: false, hotspotEnabled: true,
                                          cellularSignals: [3, 0, nil, -1, 5], phoneControls: controls)
        precondition(snapshot.needsWidgetReload(since: .init(status: weakerSignal, activity: snapshot.activity)))
        let hotspotDisabled = RelayLiveState(isConnected: true, bluetooth: .on, batteryPercent: 83,
                                              internetEnabled: false, hotspotEnabled: false,
                                              cellularSignals: [4, 0, nil, -1, 5], phoneControls: controls)
        let disabledSnapshot = WidgetConnection.Snapshot(status: hotspotDisabled, activity: snapshot.activity)
        precondition(snapshot.needsWidgetReload(since: disabledSnapshot))
        precondition(disabledSnapshot.needsWidgetReload(since: snapshot))
        let changedControls = RelayLiveState.PhoneControls(internet: false, mobileData: true, bluetoothTethering: false,
                                                           airplane: true, finding: false, ringer: true)
        let changedPhone = RelayLiveState(isConnected: true, bluetooth: .on, batteryPercent: 83,
                                           internetEnabled: false, hotspotEnabled: true,
                                           cellularSignals: [4, 0, nil, -1, 5], phoneControls: changedControls)
        let phoneSnapshot = WidgetConnection.Snapshot(status: changedPhone, activity: snapshot.activity)
        var old = pairedSnapshot
        old.lastPhoneValues = ["ringer": true]
        let waiting = WidgetConnection.Snapshot(status: restored, pairingID: old.pairingID)
        precondition(waiting.retainedValues(from: old) == ["ringer": true])
        var report = phoneSnapshot
        report.pairingID = old.pairingID
        precondition(report.retainedValues(from: old).isEmpty)
        var offline = WidgetConnection.Snapshot(status: disconnected, pairingID: old.pairingID)
        precondition(offline.retainedValues(from: old) == ["ringer": true])
        offline.pairingID = "another"
        precondition(offline.retainedValues(from: old).isEmpty)
        precondition(phoneSnapshot.needsWidgetReload(since: snapshot))
        precondition(snapshot.needsWidgetReload(since: phoneSnapshot))

        for authorized in [true, false] {
            for enabled in [true, false] {
                precondition(WidgetConnection.History.allowsPreviews(authorized: authorized, previewsEnabled: enabled) ==
                             (authorized && enabled))
            }
        }
        let token = Data(repeating: 251, count: 32).base64EncodedString()
        let latest = WidgetConnection.History.Record(token: token, title: "Test", detail: "Incoming",
                                                     date: .now, canCall: true, canMessage: true)
        let older = WidgetConnection.History.Record(token: token, title: "Older", detail: "Missed",
                                                    date: .distantPast, canCall: true, canMessage: true)
        let latestMessage = WidgetConnection.History.Record(token: token, title: "Test", detail: "Hello",
                                                            date: .now, canCall: true, canMessage: true)
        let olderMessage = WidgetConnection.History.Record(token: token, title: "Older", detail: "Hi",
                                                           date: .distantPast, canCall: true, canMessage: true)
        let history = WidgetConnection.History(calls: [latest, older], messages: [latestMessage, olderMessage])
        precondition(history.record(at: 0, in: .calls) == latest)
        precondition(history.record(at: 1, in: .calls) == older)
        precondition(history.record(at: 0, in: .messages) == latestMessage)
        precondition(history.record(at: 1, in: .messages) == olderMessage)
        precondition(history.record(at: 2, in: .messages) == nil)
        precondition(history.record(at: 4, in: .calls) == nil)
        precondition(history.record(at: -1, in: .calls) == nil)
        let emptyMessage = WidgetConnection.History.Record(token: token, title: "Test", detail: " \n ",
                                                            date: .now, canCall: true, canMessage: true)
        precondition(WidgetConnection.History(calls: [], messages: [emptyMessage]).record(at: 0, in: .messages) == nil)

        let action = WidgetConnection.HistoryAction(kind: .message, section: .messages, token: token)
        precondition(WidgetConnection.HistoryAction(url: action.url) == action)
        precondition(WidgetConnection.HistoryAction(kind: "message", section: "messages", token: token) == action)
        precondition(WidgetConnection.HistoryAction(kind: "call", section: "calls", token: token)?.kind == .call)
        precondition(WidgetConnection.HistoryAction(kind: "call", section: "messages", token: token) == nil)
        precondition(WidgetConnection.HistoryAction(kind: "call", section: "calls", token: "+12025550123") == nil)
        let messageFromCall = WidgetConnection.HistoryAction(kind: .message, section: .calls, token: token)
        precondition(WidgetConnection.HistoryAction(url: messageFromCall.url)?.fallbackURL.host == "messages")
        precondition(WidgetConnection.HistoryAction(kind: .call, section: .calls, token: token).fallbackURL.host == "calls")
        let legacyReply = URL(string: action.url.absoluteString.replacingOccurrences(of: "action=message", with: "action=reply"))!
        precondition(WidgetConnection.HistoryAction(url: legacyReply) == action)
        let wrongSection = WidgetConnection.HistoryAction(kind: .call, section: .messages, token: token)
        precondition(WidgetConnection.HistoryAction(url: wrongSection.url) == nil)
        let rawPhone = WidgetConnection.HistoryAction(kind: .call, section: .calls, token: "+12025550123")
        precondition(WidgetConnection.HistoryAction(url: rawPhone.url) == nil)

        let normal = "group.app.sbridge.ios"
        precondition(WidgetConnection.groupIdentifiers(bundleID: "app.sbridge.ios.widgets", configured: normal) == [normal])
        for bundleID in ["app.sbridge.ios.TEAM", "app.sbridge.ios.TEAM.widgets"] {
            precondition(WidgetConnection.groupIdentifiers(bundleID: bundleID, configured: normal) ==
                         ["group.app.sbridge.ios.TEAM", normal])
        }
        // ALTAppGroups (AltStore/SideStore re-sign) outranks derived/configured
        // and is de-duplicated against them.
        precondition(WidgetConnection.groupIdentifiers(
            bundleID: "app.sbridge.ios.TEAM.widgets", configured: normal,
            altGroups: ["group.app.sbridge.ios.TEAM"]) ==
            ["group.app.sbridge.ios.TEAM", normal])
        precondition(WidgetConnection.groupIdentifiers(
            bundleID: "custom.id.widgets", configured: normal,
            altGroups: ["group.custom.id.TEAM", normal]) ==
            ["group.custom.id.TEAM", normal, "group.custom.id"])
    }
}
