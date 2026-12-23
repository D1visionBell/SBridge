import AVFoundation
import SwiftUI
import UIKit

@MainActor
struct InCallView: View {
    @ObservedObject var relay: RelayController
    let callID: UUID
    let minimize: () -> Void
    @State private var speaker = false
    @State private var more = false
    @State private var keypad = false
    @State private var numberDigits = 0
    @State private var outputError: String?
    @AppStorage(SBridgeAppearance.preference) private var appearance = SBridgeAppearance.system
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        GeometryReader { geometry in
            if let call = relay.phoneCall, call.id == callID {
                ScrollView {
                    VStack(spacing: 14) {
                        IncomingSMSReply(relay: relay)
                        HStack(spacing: 6) {
                            Image("CallProviderIcon").renderingMode(.template)
                                .resizable().frame(width: 18, height: 18)
                            Text("SBridge Audio")
                            Text("·")
                            if relay.callReconnecting {
                                Text("Reconnecting…")
                            } else if relay.managedCalls[callID]?.state == .held {
                                Text("On hold")
                            } else if let date = call.connectedAt {
                                Text(date, style: .timer).monospacedDigit().fixedSize()
                                if let transport = relay.callTransport(for: callID) {
                                    CallTransportIcon(transport: transport)
                                        .font(.footnote.weight(.semibold))
                                }
                            } else {
                                Text("Connecting…")
                            }
                        }
                        .font(.headline)
                        .foregroundStyle(.secondary)
                        Text(relay.name(for: call.address))
                            .font(.largeTitle.weight(.semibold))
                            .accessibilityAddTraits(.isHeader)
                        if let line = relay.incomingLine(id: callID) {
                            Label(line, systemImage: "simcard").font(.headline).foregroundStyle(.secondary)
                        }
                        Spacer(minLength: 20)
                        if let turn = relay.pezhvakTurn {
                            if relay.muted {
                                Text(senderHealthText("Unmute the microphone to continue."))
                            } else {
                                switch turn {
                                case .invite:
                                    Text(senderHealthText("The number test passed. Start to send your live voice. Ask the caller to repeat the next two digits in reverse order."))
                                    Button(senderHealthText("Start microphone test")) { relay.acceptPezhvak(callID) }
                                        .buttonStyle(.borderedProminent)
                                case .pending:
                                    ProgressView(senderHealthText("Waiting for the speech prompt…"))
                                case .speak(let first, let second):
                                    Text(senderHealthText("Say %@ then %@ in Persian. Ask the caller to repeat them in reverse order.", first, second))
                                        .font(.title3.weight(.semibold))
                                        .accessibilityAddTraits(.isHeader)
                                }
                            }
                        } else if call.endFailed {
                            Text("Couldn’t end the call. Try again.")
                        } else if let outputError {
                            Text(sbText(outputError))
                        } else if let feedback = relay.feedback {
                            Text(sbText(feedback))
                        } else if call.connectedAt != nil && !relay.callAudioActive && !relay.callReconnecting {
                            Text("Call audio unavailable").foregroundStyle(.secondary)
                        }
                        if !relay.canEndRelayCall(call.id) {
                            Text("End this call on Android.").foregroundStyle(.secondary)
                        }
                        let size = min(78, max(44, (geometry.size.width - 80) / 3))
                        let held = relay.managedHoldState(call.id) == true
                        Grid(horizontalSpacing: 12, verticalSpacing: 20) {
                            GridRow {
                                control("Speaker", "speaker.wave.2.fill", size, selected: speaker,
                                        enabled: relay.canChangeCallOutput, action: toggleSpeaker)
                                control(held ? "Resume call" : "Hold call", held ? "play.fill" : "pause.fill", size,
                                        selected: held, enabled: relay.canHoldPhoneCall(call.id)) {
                                    relay.requestPhoneCallHold(call.id, held: !held)
                                }
                                control("Mute", "mic.slash.fill", size, selected: relay.muted,
                                        enabled: relay.canMutePhoneCall) { relay.togglePhoneCallMute(call.id) }
                            }
                            GridRow {
                                control("More", "ellipsis", size) { more = true }
                                control("End", "phone.down.fill", size,
                                        enabled: relay.canEndRelayCall(call.id), tint: .red) { relay.endPhoneCall(call.id) }
                                control("Keypad", "circle.grid.3x3.fill", size, enabled: relay.canSendCallTones && relay.pezhvakTurn == nil) { keypad = true }
                            }
                        }
                        .frame(maxWidth: 420)
                    }
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 18)
                    .padding(.top, max(20, geometry.size.height * 0.07))
                    .padding(.bottom, max(18, geometry.size.height * 0.035))
                    .frame(minHeight: geometry.size.height)
                    .frame(maxWidth: .infinity)
                }
                .sbridgeContentBounce()
            }
        }
        .background {
            let colors: [Color] = colorScheme == .dark
                ? [Color(red: 0.12, green: 0.29, blue: 0.45),
                   Color(red: 0.07, green: 0.12, blue: 0.21),
                   Color(red: 0.05, green: 0.07, blue: 0.13)]
                : [.blue.opacity(0.18), Color(uiColor: .secondarySystemBackground), Color(uiColor: .systemBackground)]
            RadialGradient(colors: colors, center: .topLeading, startRadius: 12, endRadius: 820)
                .ignoresSafeArea()
        }
        .preferredColorScheme(appearance.colorScheme)
        .confirmationDialog("Call options", isPresented: $more) {
            if relay.enhancedCalls, let held = relay.heldRelayCall, held != callID {
                Button("Swap calls") { relay.requestPhoneCallHold(held, held: false) }
            }
            if relay.enhancedCalls, relay.managedCalls[callID]?.state == .active {
                Button("Move audio to Android") {
                    if !relay.controlManagedCall(callID, action: "handset") {
                        outputError = "Couldn’t move the call."
                    }
                }
            }
            Button("Minimize call", action: minimize)
            Button("Cancel", role: .cancel) {}
        }
        .sheet(isPresented: $keypad) {
            VStack(spacing: 16) {
                Group {
                    if relay.numberTest { Text("Enter the two digits you heard") }
                    else { Text("Call keypad") }
                }.font(.title2.bold()).multilineTextAlignment(.center)
                Grid(horizontalSpacing: 16, verticalSpacing: 10) {
                    ForEach(["123", "456", "789", "*0#"], id: \.self) { row in
                        GridRow {
                            ForEach(Array(row), id: \.self) { digit in
                                Button {
                                    guard relay.sendCallTone(digit, for: callID) else {
                                        outputError = "Couldn’t send the tone. Try again."
                                        keypad = false
                                        return
                                    }
                                    if relay.numberTest {
                                        numberDigits += 1
                                        if numberDigits == 2 { keypad = false }
                                    }
                                    UISelectionFeedbackGenerator().selectionChanged()
                                } label: {
                                    Text(String(digit)).font(.title)
                                        .frame(width: 62, height: 48)
                                }
                                .buttonStyle(.bordered)
                                .disabled(relay.numberTest && !digit.isNumber)
                            }
                        }
                    }
                }
                Button("Done") { keypad = false }.frame(minHeight: 44)
            }
            .presentationDetents([.medium, .large])
            .onAppear { numberDigits = 0 }
        }
        .onChange(of: relay.numberTest) { _ in keypad = false }
        .onChange(of: relay.pezhvakTurn) { turn in if turn != nil { keypad = false } }
        .onChange(of: relay.canSendCallTones) { enabled in if !enabled { keypad = false } }
        .onAppear(perform: readRoute)
        .onReceive(NotificationCenter.default.publisher(for: AVAudioSession.routeChangeNotification)) { _ in readRoute() }
    }

    private func control(_ title: LocalizedStringKey, _ icon: String, _ size: CGFloat, selected: Bool = false,
                         enabled: Bool = true, tint: Color? = nil, action: @escaping () -> Void) -> some View {
        Button {
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            action()
        } label: {
            VStack(spacing: 7) {
                let symbol = Image(systemName: icon)
                    .font(.system(size: size * 0.36, weight: .semibold))
                    .frame(width: size, height: size)
                let color = selected ? Color.cyan : tint
                if #available(iOS 26, *) {
                    symbol.glassEffect(.regular.tint(color).interactive(enabled), in: Circle())
                } else {
                    symbol.foregroundStyle(tint == nil ? Color.primary : .white)
                        .background(color ?? .primary.opacity(0.16), in: Circle())
                }
                Text(title).font(.callout.weight(.medium))
            }
            .frame(maxWidth: .infinity)
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.45)
        .accessibilityAddTraits(selected ? [.isSelected] : [])
    }

    private func readRoute() {
        speaker = AVAudioSession.sharedInstance().currentRoute.outputs.contains { $0.portType == .builtInSpeaker }
    }

    private func toggleSpeaker() {
        do {
            let session = AVAudioSession.sharedInstance()
            let usingSpeaker = session.currentRoute.outputs.contains { $0.portType == .builtInSpeaker }
            try session.overrideOutputAudioPort(usingSpeaker ? .none : .speaker)
            relay.callOutputChanged(callID)
            outputError = nil
            readRoute()
        } catch {
            outputError = "Couldn’t change the audio output. Try again."
        }
    }
}

/// SBridge's own ringing card, shown whenever a call is ringing — in the
/// main window and over an active call (call waiting). It always offers
/// Answer + Decline: `phoneCall`/InCallView only exist after answering, and
/// unlocking mid-ring does not re-render the locked CallKit UI (which has
/// no Decline) into the unlocked form, so without this card opening
/// SBridge during a ring offered no way to decline at all. Decline with
/// SMS stays as an extra when available.
@MainActor
struct IncomingSMSReply: View {
    @ObservedObject var relay: RelayController
    @State private var decliningCall: RelayCall?
    @State private var declineText = ""
    @State private var actedCallID: String?
    @AppStorage(SBridgeLanguage.preference, store: SBridgeLanguage.sharedDefaults) private var language = SBridgeLanguage.defaultLanguage

    private var replies: [String] {
        switch language {
        case .fa: ["الان نمی‌تونم صحبت کنم. بعداً زنگ می‌زنم.", "توی جلسه‌ام. لطفاً پیام بده.", "تا چند دقیقه دیگه زنگ می‌زنم."]
        case .en: ["I can’t talk right now. I’ll call you back.", "I’m in a meeting. Please text me.", "I’ll call in a few minutes."]
        }
    }

    var body: some View {
        if let incoming = relay.ringingCallForUI ?? relay.callAvailableToDeclineWithSMS {
            VStack(spacing: 6) {
                if let line = relay.incomingLine(incoming) {
                    Label(line, systemImage: "simcard").font(.caption).foregroundStyle(.secondary)
                } else {
                    Text("Incoming call on Android").font(.caption).foregroundStyle(.secondary)
                }
                Text(relay.name(for: incoming.address)).font(.headline).lineLimit(2)
                if relay.ringingCallForUI?.id == incoming.id, let id = UUID(uuidString: incoming.id) {
                    HStack(spacing: 12) {
                        Button {
                            actedCallID = incoming.id
                            relay.declineRingingCall(id)
                        } label: {
                            Label("Decline", systemImage: "phone.down.fill")
                                .frame(maxWidth: .infinity, minHeight: 44)
                        }
                        .buttonStyle(.borderedProminent)
                        .tint(.red)
                        .accessibilityHint(Text(relay.name(for: incoming.address)))
                        Button {
                            actedCallID = incoming.id
                            relay.answerRingingCall(id)
                        } label: {
                            Label("Answer", systemImage: "phone.fill")
                                .frame(maxWidth: .infinity, minHeight: 44)
                        }
                        .buttonStyle(.borderedProminent)
                        .tint(.green)
                        .accessibilityHint(Text(relay.name(for: incoming.address)))
                    }
                    .disabled(actedCallID == incoming.id)
                }
                if relay.callAvailableToDeclineWithSMS?.id == incoming.id {
                    Button {
                        declineText = ""
                        decliningCall = incoming
                    } label: {
                        Label("Decline with SMS", systemImage: "message").frame(minHeight: 44)
                    }
                    .buttonStyle(.bordered)
                    .accessibilityHint(Text(relay.name(for: incoming.address)))
                }
            }
            .padding(.horizontal)
            .padding(.vertical, 8)
            .frame(maxWidth: .infinity)
            .background(.regularMaterial)
            .onChange(of: incoming.id) { _ in decliningCall = nil; actedCallID = nil }
            .onChange(of: incoming.address) { _ in decliningCall = nil }
            // A failed answer/decline must not leave dead buttons while the
            // call is still ringing.
            .task(id: actedCallID) {
                guard actedCallID != nil else { return }
                try? await Task.sleep(for: .seconds(3))
                if !Task.isCancelled { actedCallID = nil }
            }
            .sheet(item: $decliningCall) { call in
                NavigationStack {
                    Form {
                        Section {
                            Text(relay.name(for: call.address)).font(.headline)
                            if relay.name(for: call.address) != call.address {
                                Text(call.address).environment(\.layoutDirection, .leftToRight)
                            }
                            TextField("Text Message · SMS", text: $declineText, axis: .vertical)
                                .lineLimit(2...5)
                        }
                        Section {
                            ForEach(replies, id: \.self) { reply in
                                Button { declineText = reply } label: {
                                    Text(verbatim: reply).multilineTextAlignment(.leading)
                                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                                }
                            }
                        }
                    }
                    .navigationTitle("Decline with SMS")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) { Button("Cancel") { decliningCall = nil } }
                        ToolbarItem(placement: .confirmationAction) {
                            Button("Send") {
                                guard relay.callAvailableToDeclineWithSMS?.address == call.address else { return }
                                if relay.declineWithSMS(call.id, body: declineText) { decliningCall = nil }
                            }
                            .disabled(declineText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ||
                                      declineText.utf8.count > 1_024 || relay.callAvailableToDeclineWithSMS?.id != call.id)
                        }
                    }
                }
            }
        }
    }
}
