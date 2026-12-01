import Foundation
import Vision

@objc(QrCore)
final class QrCore: NSObject {

  @objc
  static func requiresMainQueueSetup() -> Bool {
    false
  }

  @objc(parsePayload:resolver:rejecter:)
  func parsePayload(
    _ input: String,
    resolver resolve: @escaping RCTPromiseResolveBlock,
    rejecter reject: @escaping RCTPromiseRejectBlock
  ) {
    guard let parsed = qr_parse_payload(input) else {
      reject("QR_PARSE_FAILED", "Rust QR core returned no result", nil)
      return
    }
    let json = String(cString: parsed)
    qr_free_string(parsed)
    resolve(json)
  }

  @objc(scanImage:resolver:rejecter:)
  func scanImage(
    _ uriString: String,
    resolver resolve: @escaping RCTPromiseResolveBlock,
    rejecter reject: @escaping RCTPromiseRejectBlock
  ) {
    guard let url = URL(string: uriString) else {
      reject("SCAN_IMAGE_FAILED", "Invalid image path", nil)
      return
    }
    let request = VNDetectBarcodesRequest { request, error in
      if let error = error {
        reject("SCAN_IMAGE_FAILED", error.localizedDescription, error)
        return
      }
      let results = request.results as? [VNBarcodeObservation] ?? []
      if let value = results.first?.payloadStringValue, !value.isEmpty {
        resolve(value)
      } else {
        reject("NO_CODE_FOUND", "No code found in this image", nil)
      }
    }
    let handler = VNImageRequestHandler(url: url, options: [:])
    do {
      try handler.perform([request])
    } catch {
      reject("SCAN_IMAGE_FAILED", error.localizedDescription, error)
    }
  }
}
