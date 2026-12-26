import AVFoundation
import Capacitor
import UIKit

// Reads one QR code with the phone's camera and hands its text to the page that asked.
// What the text means is for the page to decide (static/scan.js accepts a Chekium sign-in
// code and nothing else). No picture is kept or sent anywhere.

class ChekiumScanPlugin: CAPPlugin, CAPBridgedPlugin {
    let identifier = "ChekiumScanPlugin"
    let jsName = "ChekiumScan"
    let pluginMethods: [CAPPluginMethod] = [
        CAPPluginMethod(name: "scan", returnType: CAPPluginReturnPromise),
    ]

    @objc func scan(_ call: CAPPluginCall) {
        AVCaptureDevice.requestAccess(for: .video) { granted in
            DispatchQueue.main.async {
                guard granted else { return call.reject("Chekium has no access to the camera. Allow it in Settings, then try again.") }
                guard let host = self.bridge?.viewController else { return call.reject("The scanner could not start.") }
                let scanner = ScanViewController()
                scanner.done = { text in
                    if let text = text {
                        call.resolve(["text": text])
                    } else {
                        call.reject("Scanning was cancelled.")
                    }
                }
                scanner.failed = { call.reject("The scanner could not start: this device has no camera to use.") }
                scanner.modalPresentationStyle = .fullScreen
                host.present(scanner, animated: true)
            }
        }
    }
}

/// The camera picture with a Cancel button; closes itself on the first QR code it reads.
final class ScanViewController: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
    var done: ((String?) -> Void)?
    var failed: (() -> Void)?
    private let session = AVCaptureSession()
    private var preview: AVCaptureVideoPreviewLayer?
    private var finished = false

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black

        guard let camera = AVCaptureDevice.default(for: .video), let input = try? AVCaptureDeviceInput(device: camera), session.canAddInput(input) else { return }
        session.addInput(input)
        let output = AVCaptureMetadataOutput()
        guard session.canAddOutput(output) else { return }
        session.addOutput(output)
        output.setMetadataObjectsDelegate(self, queue: .main)
        output.metadataObjectTypes = [.qr]

        let layer = AVCaptureVideoPreviewLayer(session: session)
        layer.videoGravity = .resizeAspectFill
        layer.frame = view.bounds
        view.layer.addSublayer(layer)
        preview = layer

        let hint = UILabel()
        hint.text = "Point the camera at the code on the sign-in page"
        hint.textColor = .white
        hint.font = .preferredFont(forTextStyle: .subheadline)
        hint.textAlignment = .center
        hint.numberOfLines = 0
        hint.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(hint)

        let cancel = UIButton(type: .system)
        cancel.setTitle("Cancel", for: .normal)
        cancel.setTitleColor(.white, for: .normal)
        cancel.titleLabel?.font = .preferredFont(forTextStyle: .headline)
        cancel.addTarget(self, action: #selector(cancelTapped), for: .touchUpInside)
        cancel.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(cancel)

        NSLayoutConstraint.activate([
            hint.leadingAnchor.constraint(equalTo: view.layoutMarginsGuide.leadingAnchor),
            hint.trailingAnchor.constraint(equalTo: view.layoutMarginsGuide.trailingAnchor),
            hint.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor, constant: 24),
            cancel.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            cancel.bottomAnchor.constraint(equalTo: view.safeAreaLayoutGuide.bottomAnchor, constant: -24),
        ])
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        preview?.frame = view.bounds
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        // No camera (a simulator): say so instead of showing a black screen.
        guard preview != nil else {
            finished = true
            return dismiss(animated: true) { self.failed?() }
        }
        let session = self.session
        DispatchQueue.global(qos: .userInitiated).async { session.startRunning() }
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        let session = self.session
        DispatchQueue.global(qos: .userInitiated).async { if session.isRunning { session.stopRunning() } }
    }

    private func finish(_ text: String?) {
        guard !finished else { return }
        finished = true
        dismiss(animated: true) { self.done?(text) }
    }

    @objc private func cancelTapped() { finish(nil) }

    func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput metadataObjects: [AVMetadataObject], from connection: AVCaptureConnection) {
        guard let code = metadataObjects.first as? AVMetadataMachineReadableCodeObject, code.type == .qr, let text = code.stringValue else { return }
        finish(text)
    }
}
