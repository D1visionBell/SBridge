import AVFoundation
import PhotosUI
import SwiftUI
import UIKit
import Vision
import VisionKit

@MainActor
struct ScannerSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var problem = false
    @State private var invalidCode = false
    @State private var pairingImage: PhotosPickerItem?
    @State private var camera = AVCaptureDevice.authorizationStatus(for: .video)
    let scanned: (String) -> Void

    /// Only a refusal can be changed in Settings. Before the first request, iOS asks in place.
    private var cameraRefused: Bool { camera == .denied || camera == .restricted }

    var body: some View {
        NavigationStack {
            if DataScannerViewController.isSupported && camera == .notDetermined {
                // The scanner reports itself unavailable until the person answers the camera prompt.
                ProgressView()
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .navigationTitle("Scan QR Code")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar { cancel }
            } else if DataScannerViewController.isSupported && DataScannerViewController.isAvailable && !problem {
                QRScanner(
                    scanned: { code in
                        if RelayWire.pairingSecret(code) != nil {
                            scanned(code)
                        } else {
                            invalidCode = true
                        }
                    },
                    failed: { problem = true }
                )
                .overlay(alignment: .bottom) {
                    VStack(spacing: 8) {
                        Text(sbText(invalidCode ? "Use the code shown by SBridge on Android." : "Center the QR code in the camera."))
                            .font(.footnote)
                            .multilineTextAlignment(.center)
                        imagePicker
                    }
                    .padding(12)
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 18))
                    .padding()
                }
                .navigationTitle("Scan QR Code")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar { cancel }
            } else {
                ScrollView {
                    VStack(spacing: 12) {
                        SBridgeEmptyState("Camera Unavailable", systemImage: "camera",
                                         description: Text(DataScannerViewController.isSupported && cameraRefused
                                             ? LocalizedStringKey("Allow camera access to scan the pairing code.")
                                             : LocalizedStringKey("Choose an image of the pairing QR code.")))
                        imagePicker
                        if invalidCode {
                            Text("Use the code shown by SBridge on Android.")
                                .foregroundStyle(.secondary)
                                .padding()
                        }
                        if DataScannerViewController.isSupported && cameraRefused {
                            Button("Open Settings") {
                                if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                                dismiss()
                            }
                            .buttonStyle(.bordered)
                        }
                    }
                    .frame(maxWidth: 480)
                    .frame(maxWidth: .infinity)
                    .padding()
                }
                .navigationTitle("Scan QR Code")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar { cancel }
            }
        }
        .task(id: pairingImage) { if let pairingImage { await importPairingImage(pairingImage) } }
        .task { await requestCameraIfNeeded() }
    }

    private var imagePicker: some View {
        PhotosPicker(selection: $pairingImage, matching: .images) {
            Label("Choose Pairing Image", systemImage: "photo")
        }
        .buttonStyle(.borderedProminent)
    }

    private func requestCameraIfNeeded() async {
        camera = AVCaptureDevice.authorizationStatus(for: .video)
        guard DataScannerViewController.isSupported, camera == .notDetermined else { return }
        _ = await AVCaptureDevice.requestAccess(for: .video)
        guard !Task.isCancelled else { return }
        camera = AVCaptureDevice.authorizationStatus(for: .video)
    }

    private func importPairingImage(_ item: PhotosPickerItem) async {
        let data = try? await item.loadTransferable(type: Data.self)
        guard !Task.isCancelled else { return }
        let request = VNDetectBarcodesRequest()
        request.symbologies = [.qr]
        defer { pairingImage = nil }
        if let data, (try? VNImageRequestHandler(data: data).perform([request])) != nil,
           let code = request.results?.compactMap(\.payloadStringValue)
               .first(where: { RelayWire.pairingSecret($0) != nil }) {
            scanned(code)
        } else {
            invalidCode = true
        }
    }

    private var cancel: some ToolbarContent {
        ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
    }
}

@MainActor
private struct QRScanner: UIViewControllerRepresentable {
    let scanned: (String) -> Void
    let failed: () -> Void

    func makeUIViewController(context: Context) -> ScannerController {
        ScannerController(scanned: scanned, failed: failed)
    }

    func updateUIViewController(_ controller: ScannerController, context: Context) {
        controller.scanned = scanned
        controller.failed = failed
    }
}

@MainActor
private final class ScannerController: UIViewController, DataScannerViewControllerDelegate {
    var scanned: (String) -> Void
    var failed: () -> Void

    private let scanner = DataScannerViewController(
        recognizedDataTypes: [.barcode(symbologies: [.qr])],
        qualityLevel: .accurate,
        recognizesMultipleItems: true,
        isHighFrameRateTrackingEnabled: false,
        isPinchToZoomEnabled: true,
        isGuidanceEnabled: true,
        isHighlightingEnabled: true
    )

    init(scanned: @escaping (String) -> Void, failed: @escaping () -> Void) {
        self.scanned = scanned
        self.failed = failed
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("Use the pairing scanner constructor.") }

    override func viewDidLoad() {
        super.viewDidLoad()
        scanner.delegate = self
        addChild(scanner)
        scanner.view.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(scanner.view)
        NSLayoutConstraint.activate([
            scanner.view.topAnchor.constraint(equalTo: view.topAnchor),
            scanner.view.bottomAnchor.constraint(equalTo: view.bottomAnchor),
            scanner.view.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            scanner.view.trailingAnchor.constraint(equalTo: view.trailingAnchor)
        ])
        scanner.didMove(toParent: self)
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        do {
            try scanner.startScanning()
        } catch {
            failed()
        }
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        scanner.stopScanning()
    }

    func dataScanner(_ dataScanner: DataScannerViewController, didAdd addedItems: [RecognizedItem],
                     allItems: [RecognizedItem]) {
        read(allItems)
    }

    func dataScanner(_ dataScanner: DataScannerViewController, didUpdate updatedItems: [RecognizedItem],
                     allItems: [RecognizedItem]) {
        // The first detection can precede a readable payload.
        read(allItems)
    }

    func dataScanner(_ dataScanner: DataScannerViewController, didTapOn item: RecognizedItem) {
        read([item])
    }

    private func read(_ items: [RecognizedItem]) {
        let codes = items.compactMap { item -> String? in
            guard case .barcode(let barcode) = item else { return nil }
            return barcode.payloadStringValue
        }
        if let code = codes.first(where: { RelayWire.pairingSecret($0) != nil }) ?? codes.first {
            scanned(code)
        }
    }

    func dataScanner(_ dataScanner: DataScannerViewController,
                     becameUnavailableWithError error: DataScannerViewController.ScanningUnavailable) {
        failed()
    }
}
