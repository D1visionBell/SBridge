import Contacts
import ContactsUI
import PhotosUI
import ImageIO
import SwiftUI
import UIKit

private func thumbnail(_ data: Data, size: Int) -> UIImage? {
    guard let source = CGImageSourceCreateWithData(data as CFData, nil),
          let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
              kCGImageSourceCreateThumbnailFromImageAlways: true,
              kCGImageSourceCreateThumbnailWithTransform: true,
              kCGImageSourceThumbnailMaxPixelSize: size
          ] as CFDictionary) else { return nil }
    return UIImage(cgImage: image)
}

@MainActor private let contactThumbnails: NSCache<NSString, UIImage> = {
    let cache = NSCache<NSString, UIImage>()
    cache.countLimit = 160
    cache.totalCostLimit = 8 * 1024 * 1024
    return cache
}()

@MainActor func clearContactThumbnails() { contactThumbnails.removeAllObjects() }

@MainActor func contactPicture(_ encoded: String) -> UIImage? {
    if let cached = contactThumbnails.object(forKey: encoded as NSString) { return cached }
    guard encoded.utf8.count <= 16384, let bytes = Data(base64Encoded: encoded) else { return nil }
    guard let image = thumbnail(bytes, size: 160) else { return nil }
    contactThumbnails.setObject(image, forKey: encoded as NSString, cost: Int(image.size.width * image.size.height) * 4)
    return image
}

private func contactJPEG(_ data: Data) -> String? {
    guard let image = thumbnail(data, size: 512) else { return nil }
    let scale = 160 / min(image.size.width, image.size.height)
    let width = image.size.width * scale, height = image.size.height * scale
    let format = UIGraphicsImageRendererFormat()
    format.scale = 1
    let square = UIGraphicsImageRenderer(size: CGSize(width: 160, height: 160), format: format).image { _ in
        image.draw(in: CGRect(x: (160 - width) / 2, y: (160 - height) / 2, width: width, height: height))
    }
    for quality in [0.82, 0.64, 0.45, 0.28] {
        if let jpeg = square.jpegData(compressionQuality: CGFloat(quality)), jpeg.count <= 12288 {
            return jpeg.base64EncodedString()
        }
    }
    return nil
}

extension ContactWriteStatus {
    var message: LocalizedStringResource {
        switch self {
        case .saved: "Contact saved on Android."
        case .duplicate: "A number is already on another contact or appears twice."
        case .denied: "Connect and allow contact edits on Android."
        case .invalid: "Enter valid phone numbers, one per line."
        case .stale: "This contact changed on Android. Sync and open it again."
        case .readOnly: "Edit this linked or read-only contact on Android."
        case .unconfirmed: "The Android phone didn’t confirm the change. Sync before retrying."
        case .busy, .failed: "Couldn’t save the contact change. Try again."
        }
    }
}

@MainActor
struct ContactEditor: View {
    @ObservedObject var relay: RelayController
    let original: RelayContact?
    @Environment(\.dismiss) private var dismiss
    @State private var name: String
    @State private var numbers: [Phone]
    @State private var problem: ContactWriteStatus?

    @State private var selection: PhotosPickerItem?
    @State private var photoChange: String?
    @State private var photoError = false
    @State private var loadingPhoto = false

    private var photoSection: some View {
        Section {
            if let value = photoChange ?? original?.photo, !value.isEmpty {
                Avatar(name: name, size: 80, photo: value).frame(maxWidth: .infinity)
                Button(senderHealthText("Remove Photo"), role: .destructive) {
                    photoChange = original?.photo == nil ? nil : ""
                    photoError = false
                }
            }
            PhotosPicker(selection: $selection, matching: .images) {
                Label(senderHealthText("Choose Photo"), systemImage: "photo")
            }
            if loadingPhoto { ProgressView() }
            if photoError { Text(senderHealthText("Could not read this photo. Try another one.")).foregroundStyle(.secondary) }
        }
        .disabled(loadingPhoto || relay.contactWritePending)
        .onChange(of: selection) { item in
            guard let item else { return }
            loadingPhoto = true
            Task {
                defer { loadingPhoto = false; selection = nil }
                guard let data = try? await item.loadTransferable(type: Data.self),
                      let encoded = contactJPEG(data) else { photoError = true; return }
                photoError = false
                photoChange = encoded
            }
        }
    }

    private struct Phone: Identifiable {
        let id = UUID()
        var value: String
    }

    init(relay: RelayController, original: RelayContact?, initialNumber: String = "") {
        self.relay = relay
        self.original = original
        _name = State(initialValue: original?.name ?? "")
        _numbers = State(initialValue: (original?.numbers ?? [initialNumber]).map { Phone(value: $0) })
    }

    var body: some View {
        NavigationStack {
            Form {
                if relay.contactPhotos { photoSection }
                Section("Name") {
                    TextField("Name", text: $name)
                        .textContentType(.name)
                        .textInputAutocapitalization(.words)
                }
                Section("Phone Numbers") {
                    ForEach($numbers) { $phone in
                        TextField("Phone Number", text: $phone.value)
                            .textContentType(.telephoneNumber)
                            .keyboardType(.phonePad)
                            .environment(\.layoutDirection, .leftToRight)
                    }
                    .onDelete { numbers.remove(atOffsets: $0) }
                    if numbers.count < 24 {
                        Button { numbers.append(Phone(value: "")) } label: { Label("Add Phone Number", systemImage: "plus") }
                    }
                }
                if let problem {
                    Text(problem.message).foregroundStyle(.secondary)
                } else if !relay.canWriteContacts {
                    Text(ContactWriteStatus.denied.message).foregroundStyle(.secondary)
                }
                if relay.contactWritePending { ProgressView() }
            }
            .navigationTitle(original == nil ? Text("Add Contact on Android") : Text("Edit Contact on Android"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }.disabled(relay.contactWritePending)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save", action: save)
                        .disabled(loadingPhoto || !relay.canWriteContacts || relay.contactWritePending || problem == .stale || problem == .readOnly)
                }
            }
        }
        .interactiveDismissDisabled(relay.contactWritePending)
    }

    private func save() {
        let values = numbers.map { $0.value.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        guard !values.isEmpty else { problem = .invalid; return }
        problem = nil
        relay.saveContact(original, name: name, numbers: values, photo: photoChange) { status in
            if status == .saved { dismiss() } else { problem = status }
        }
    }
}

@MainActor
struct PhoneContactActions: UIViewControllerRepresentable {
    let number: String
    let finish: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator(finish) }

    func makeUIViewController(context: Context) -> UINavigationController {
        let contact = CNMutableContact()
        contact.phoneNumbers = [CNLabeledValue(label: CNLabelPhoneNumberMobile, value: CNPhoneNumber(stringValue: number))]
        let editor = CNContactViewController(forUnknownContact: contact)
        editor.contactStore = CNContactStore()
        editor.allowsActions = false
        editor.delegate = context.coordinator
        editor.navigationItem.rightBarButtonItem = UIBarButtonItem(
            barButtonSystemItem: .cancel, target: context.coordinator, action: #selector(Coordinator.cancel)
        )
        return UINavigationController(rootViewController: editor)
    }

    func updateUIViewController(_ controller: UINavigationController, context: Context) {}

    @MainActor
    final class Coordinator: NSObject, CNContactViewControllerDelegate {
        let finish: () -> Void
        init(_ finish: @escaping () -> Void) { self.finish = finish }

        @objc func cancel() { finish() }

        func contactViewController(_ viewController: CNContactViewController, didCompleteWith contact: CNContact?) {
            finish()
        }
    }
}

@MainActor
struct ContactImportPicker: UIViewControllerRepresentable {
    let finish: ([RelayContact]) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(finish) }

    func makeUIViewController(context: Context) -> CNContactPickerViewController {
        let picker = CNContactPickerViewController()
        picker.delegate = context.coordinator
        picker.predicateForEnablingContact = NSPredicate(format: "phoneNumbers.@count > 0")
        picker.displayedPropertyKeys = [CNContactPhoneNumbersKey, CNContactUrlAddressesKey]
        return picker
    }

    func updateUIViewController(_ picker: CNContactPickerViewController, context: Context) {}

    @MainActor
    final class Coordinator: NSObject, CNContactPickerDelegate {
        let finish: ([RelayContact]) -> Void
        init(_ finish: @escaping ([RelayContact]) -> Void) { self.finish = finish }

        func contactPickerDidCancel(_ picker: CNContactPickerViewController) { finish([]) }

        func contactPicker(_ picker: CNContactPickerViewController, didSelect contacts: [CNContact]) {
            let selected = contacts.compactMap { contact -> RelayContact? in
                guard contact.isKeyAvailable(CNContactPhoneNumbersKey), !contact.phoneNumbers.isEmpty else { return nil }
                if contact.isKeyAvailable(CNContactUrlAddressesKey),
                   contact.urlAddresses.contains(where: { let v = $0.value as String; return v.hasPrefix("x-sbridge-managed:") || v.hasPrefix("x-easycall-managed:") }) { return nil }
                let formatterKeys = CNContactFormatter.descriptorForRequiredKeys(for: .fullName)
                let name = contact.areKeysAvailable([formatterKeys])
                    ? CNContactFormatter.string(from: contact, style: .fullName) ?? "" : ""
                return RelayContact(id: "iphone:" + contact.identifier, name: name,
                                    numbers: contact.phoneNumbers.map { $0.value.stringValue })
            }
            finish(selected)
        }
    }
}

@MainActor
struct ContactImportReview: View {
    @ObservedObject var relay: RelayController
    enum Target: Equatable { case sender, sbridge }
    let target: Target
    @Environment(\.dismiss) private var dismiss
    @State private var selection = ContactImportSelection()
    @State private var loading = true
    @State private var choosingManually = false
    @State private var progress = 0
    @State private var saved = 0
    @State private var duplicates = 0
    @State private var problem: ContactWriteStatus?
    @State private var started = false
    @State private var running = false
    @State private var stopRequested = false
    @State private var linkLost = false

    private var canImport: Bool { target == .sbridge || relay.canWriteContacts }

    var body: some View {
        NavigationStack {
            List {
                if started {
                    Section {
                        ProgressView(value: Double(progress), total: Double(max(1, selection.ids.count)))
                        if target == .sender {
                            Text("Saved on Android: \(saved)")
                            if duplicates > 0 { Text("Duplicates skipped: \(duplicates)") }
                        } else if problem == nil {
                            Text("Contacts Imported")
                        }
                        if let problem { Text(problem.message).foregroundStyle(.secondary) }
                    }
                }
                Section {
                    if loading {
                        ProgressView()
                    } else if selection.candidates.isEmpty {
                        Text("No Contacts to Import").foregroundStyle(.secondary)
                    }
                    if !started && !selection.candidates.isEmpty {
                        Button(selection.allSelected ? LocalizedStringKey("Deselect All") : "Select All") {
                            selection.toggleAll()
                        }
                    }
                    ForEach(started ? selection.selected : selection.candidates) { contact in
                        if started {
                            contactRow(contact)
                        } else {
                            Toggle(isOn: Binding(
                                get: { selection.ids.contains(contact.id) },
                                set: { selection.select(contact.id, $0) }
                            )) {
                                contactRow(contact)
                            }
                        }
                    }
                } footer: {
                    if target == .sender {
                        Text("SBridge sends the names and phone numbers you selected to the linked Android phone.")
                    } else {
                        Text("SBridge keeps the selected contacts on this device.")
                    }
                }
                if !started && !loading {
                    Section {
                        Button("Choose Contacts Manually") { choosingManually = true }
                    }
                }
            }
            .navigationTitle(target == .sender ? LocalizedStringKey("Import Contacts to Android") : "Import Contacts to SBridge")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    if running {
                        Button("Stop") { stopRequested = true }.disabled(stopRequested)
                    } else {
                        Button(started ? LocalizedStringKey("Done") : LocalizedStringKey("Cancel")) { dismiss() }
                    }
                }
                if !started {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Import") { Task { await runImport() } }
                            .disabled(selection.ids.isEmpty || !canImport)
                    }
                }
            }
        }
        .interactiveDismissDisabled(running)
        .task {
            guard loading else { return }
            if CNContactStore.authorizationStatus(for: .contacts) == .notDetermined {
                _ = try? await CNContactStore().requestAccess(for: .contacts)
            }
            let contacts = await fetchPhoneContacts(excludingManagedCopies: true)
            guard !Task.isCancelled else { return }
            appendCandidates(contacts, select: false)
            loading = false
        }
        .sheet(isPresented: $choosingManually) {
            ContactImportPicker { contacts in
                appendCandidates(contacts, select: true)
                choosingManually = false
            }
        }
        .onChange(of: relay.canWriteContacts) { allowed in
            if target == .sender && started && !allowed { linkLost = true }
        }
    }

    private func appendCandidates(_ contacts: [RelayContact], select: Bool) {
        selection.add(contacts.filter { $0.numbers.contains { ContactRules.numberKey($0) != nil } }, select: select)
    }

    private func contactRow(_ contact: RelayContact) -> some View {
        VStack(alignment: .leading) {
            Text(contact.name.isEmpty ? sbText("No Name") : contact.name)
            Text(contact.numbers.joined(separator: "\n"))
                .font(.subheadline)
                .foregroundStyle(.secondary)
        }
    }

    private func runImport() async {
        let contacts = selection.selected
        guard !started, !contacts.isEmpty, canImport else { return }
        started = true
        if target == .sbridge {
            if !relay.importDeviceContacts(contacts) { problem = .failed }
            progress = contacts.count
            return
        }
        running = true
        defer { running = false }
        for contact in contacts {
            if stopRequested { break }
            if linkLost || !relay.canWriteContacts { problem = .denied; break }
            let status = await withCheckedContinuation { (continuation: CheckedContinuation<ContactWriteStatus, Never>) in
                relay.saveContact(nil, name: contact.name, numbers: contact.numbers) { continuation.resume(returning: $0) }
            }
            progress += 1
            if status == .saved { saved += 1 }
            else if status == .duplicate { duplicates += 1 }
            else if status == .invalid { problem = status }
            else { problem = status; break }
        }
    }
}

@MainActor
struct ContactCopiesSettings: View {
    @ObservedObject var relay: RelayController
    @ObservedObject private var copies = ContactCopies.shared
    @Environment(\.openURL) private var openURL
    @State private var requesting = false
    @State private var remove = false

    var body: some View {
        Section {
            Toggle("Copy to iPhone Contacts", isOn: Binding(get: { copies.enabled }, set: change))
                .tint(Color(uiColor: .systemGreen))
                .disabled(requesting || (!copies.enabled && (!relay.sharesContacts || relay.status != .connected)))
            switch copies.status {
            case .idle: EmptyView()
            case .working: ProgressView("Updating SBridge copies…")
            case .copied(let count): Text("SBridge copies: \(count)").foregroundStyle(.secondary)
            case .permission, .cleanupPermission:
                Text(copies.status == .permission ? LocalizedStringKey("Allow full Contacts access to create copies.") :
                    LocalizedStringKey("Allow full Contacts access to remove SBridge copies."))
                Button("Open Settings") {
                    if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                }
            case .failure:
                Text("SBridge couldn’t update its contact copies.")
                Button("Retry Contact Copies") { relay.syncNow() }.disabled(!relay.canSync)
            case .cleanupFailure:
                Text("SBridge couldn’t verify every copy. Review the SBridge group in Contacts.")
                Button("Retry Removing Copies") { copies.resumeCleanup() }
            }
        } header: {
            Text("Contacts")
        } footer: {
            Text("Copies appear in the SBridge group. Turning this off removes copies SBridge manages. Requires contact sharing on Android.")
        }
        .confirmationDialog("Remove SBridge Copies?", isPresented: $remove, titleVisibility: .visible) {
            Button("Remove SBridge Copies", role: .destructive) { copies.stop() }
        }
    }

    private func change(_ enabled: Bool) {
        guard enabled else { remove = true; return }
        requesting = true
        Task {
            defer { requesting = false }
            if await copies.enable() {
                if relay.status == .connected && relay.sharesContacts { relay.syncNow() }
                else { copies.stop() }
            }
        }
    }
}
