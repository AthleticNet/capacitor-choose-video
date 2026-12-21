import Foundation
import UIKit
import Capacitor
import AVFoundation
import Photos
import PhotosUI
import UniformTypeIdentifiers

/**
 * Please read the Capacitor iOS Plugin Development Guide
 * here: https://capacitorjs.com/docs/plugins/ios
 */
@objc(CapacitorChooseVideo)
public class CapacitorChooseVideo: CAPPlugin, CAPBridgedPlugin, PHPickerViewControllerDelegate, UIAdaptivePresentationControllerDelegate {
    public let identifier = "CapacitorChooseVideo"
    public let jsName = "CapacitorChooseVideo"
    public let pluginMethods: [CAPPluginMethod] = [
        CAPPluginMethod(name: "getVideo", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "checkPermissions", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "requestPermissions", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "requestFilesystemAccess", returnType: CAPPluginReturnPromise)
    ]

    private static let cancelMessage = "User cancelled photos app"
    private static let cancelCode = "CANCELLED"

    /// The pending getVideo call. Cleared as soon as it is resolved or rejected, so it settles once.
    private var pendingCall: CAPPluginCall?

    // MARK: - Permissions

    @objc override public func checkPermissions(_ call: CAPPluginCall) {
        call.resolve(permissionStatus())
    }

    /// Requests the listed permissions ("camera", "photos"; default both) one after another, then resolves the status.
    @objc override public func requestPermissions(_ call: CAPPluginCall) {
        let requested = call.getArray("permissions", String.self) ?? ["camera", "photos"]

        let requestPhotos = {
            guard requested.contains("photos"), PHPhotoLibrary.authorizationStatus(for: .readWrite) == .notDetermined else {
                call.resolve(self.permissionStatus())
                return
            }
            PHPhotoLibrary.requestAuthorization(for: .readWrite) { _ in
                call.resolve(self.permissionStatus())
            }
        }

        if requested.contains("camera"), AVCaptureDevice.authorizationStatus(for: .video) == .notDetermined {
            AVCaptureDevice.requestAccess(for: .video) { _ in requestPhotos() }
        } else {
            requestPhotos()
        }
    }

    private func permissionStatus() -> [String: String] {
        let camera: String
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized: camera = "granted"
        case .notDetermined: camera = "prompt"
        default: camera = "denied"
        }

        let photos: String
        switch PHPhotoLibrary.authorizationStatus(for: .readWrite) {
        case .authorized, .limited: photos = "granted"
        case .notDetermined: photos = "prompt"
        default: photos = "denied"
        }

        return ["camera": camera, "photos": photos]
    }

    /// Deprecated: use requestPermissions. Kept for apps that still call it.
    @objc func requestFilesystemAccess(_ call: CAPPluginCall) {
        let status = PHPhotoLibrary.authorizationStatus(for: .readWrite)
        switch status {
        case .authorized, .limited:
            call.resolve(["hasPermission": true])
        case .notDetermined:
            PHPhotoLibrary.requestAuthorization(for: .readWrite) { newStatus in
                if newStatus == .authorized || newStatus == .limited {
                    call.resolve(["hasPermission": true])
                } else {
                    call.reject("User denied access to photos")
                }
            }
        default:
            call.reject("User denied access to photos")
        }
    }

    /// Opens the system photo picker for videos. It needs no photo library permission.
    @objc func getVideo(_ call: CAPPluginCall) {
        DispatchQueue.main.async {
            guard let viewController = self.bridge?.viewController else {
                call.reject("Unable to show the video picker")
                return
            }

            // The picker on screen keeps its call; a second getVideo can't present another one.
            if viewController.presentedViewController is PHPickerViewController {
                call.reject("A video picker is already open")
                return
            }
            // A call left over from a picker that is no longer shown is abandoned.
            self.settle { $0.reject(Self.cancelMessage, Self.cancelCode) }
            self.pendingCall = call

            var config = PHPickerConfiguration()
            config.filter = .videos
            config.selectionLimit = 1
            // Converts HEVC to H.264 when needed, like UIImagePickerController did, so uploads stay playable everywhere.
            config.preferredAssetRepresentationMode = .compatible

            let picker = PHPickerViewController(configuration: config)
            picker.delegate = self
            picker.presentationController?.delegate = self
            viewController.present(picker, animated: true)
        }
    }

    public func picker(_ picker: PHPickerViewController, didFinishPicking results: [PHPickerResult]) {
        picker.dismiss(animated: true)

        // Take the call now, so a getVideo started while this video is copying gets its own result.
        guard let call = pendingCall else { return }
        pendingCall = nil

        guard let provider = results.first?.itemProvider,
              provider.hasItemConformingToTypeIdentifier(UTType.movie.identifier) else {
            call.reject(Self.cancelMessage, Self.cancelCode)
            return
        }

        provider.loadFileRepresentation(forTypeIdentifier: UTType.movie.identifier) { url, error in
            // The system deletes `url` when this handler returns, so copy it now.
            do {
                guard let url = url else {
                    throw error ?? CocoaError(.fileReadUnknown)
                }
                let copy = try self.copyToTemporaryFolder(url, suggestedName: provider.suggestedName)
                let size = (try FileManager.default.attributesOfItem(atPath: copy.path)[.size] as? NSNumber)?.intValue ?? 0
                let mimeType = UTType(filenameExtension: copy.pathExtension)?.preferredMIMEType ?? "video/quicktime"
                let result: [String: Any] = [
                    "path": copy.absoluteString,
                    "name": copy.lastPathComponent,
                    "size": size,
                    "mimeType": mimeType
                ]
                call.resolve(result)
            } catch {
                CAPLog.print("CapacitorChooseVideo: could not copy picked video: \(error)")
                call.reject("Could not read the chosen video", nil, error)
            }
        }
    }

    /// Swiping the picker down does not always call `picker(_:didFinishPicking:)`.
    public func presentationControllerDidDismiss(_ presentationController: UIPresentationController) {
        settle { $0.reject(Self.cancelMessage, Self.cancelCode) }
    }

    /// Resolves or rejects the pending call once. Runs right away on the main thread, otherwise hops to it.
    private func settle(_ finish: @escaping (CAPPluginCall) -> Void) {
        let run = {
            guard let call = self.pendingCall else { return }
            self.pendingCall = nil
            finish(call)
        }
        if Thread.isMainThread {
            run()
        } else {
            DispatchQueue.main.async(execute: run)
        }
    }

    /// Copies the picked video straight into tmp/, named after the photo (lowercase extension).
    /// It goes in tmp/ itself, not a subfolder, because apps look for tmp/<file name> when iOS moves
    /// the app's folders. Copies are not deleted here: apps may keep the path and upload later.
    private func copyToTemporaryFolder(_ source: URL, suggestedName: String?) throws -> URL {
        let fileManager = FileManager.default
        let tmp = fileManager.temporaryDirectory

        let invalid = CharacterSet(charactersIn: "/\\:*?\"<>|")
        let cleaned = (suggestedName ?? "")
            .components(separatedBy: invalid).joined(separator: "_")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        // suggestedName may already end in a video extension ("IMG_1234.MOV"); drop it so it isn't doubled.
        let suggestedExt = (cleaned as NSString).pathExtension
        let hasVideoExt = UTType(filenameExtension: suggestedExt)?.conforms(to: .audiovisualContent) ?? false
        let named = hasVideoExt ? (cleaned as NSString).deletingPathExtension : cleaned
        let stem = named.isEmpty ? source.deletingPathExtension().lastPathComponent : named
        let ext = source.pathExtension.isEmpty ? "mov" : source.pathExtension.lowercased()

        var destination = tmp.appendingPathComponent(stem).appendingPathExtension(ext)
        if fileManager.fileExists(atPath: destination.path) {
            let unique = "\(stem)-\(UUID().uuidString.prefix(8))"
            destination = tmp.appendingPathComponent(unique).appendingPathExtension(ext)
        }
        try fileManager.copyItem(at: source, to: destination)
        return destination
    }
}
