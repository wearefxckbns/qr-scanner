# Changelog

## 1.1.7

- Fixed CCCD expiry-date derivation from the QR code so the BAC/PACE key
  uses the correct expiry date instead of the date of birth.

## 1.1.6

- Removed the camera permission screen; the app now only shows the system
  permission dialog when camera access is needed.

## 1.1.5

- NFC now scans in the background with no NFC button or input fields.
- MRZ data for opening the CCCD chip is captured automatically from the
  CCCD QR code.

## 1.1.4

- Added NFC CCCD chip reading with PACE (ECDH generic mapping) and BAC
  fallback, reading EF.COM, DG1, DG2, and EF.SOD.

## 1.1.3

- Payment QR results show readable bank transfer details.

## 1.1.0

- Camera scanning for QR codes and common barcodes with ML Kit and ZXing.
- Payload parsing in Rust: URL, Wi-Fi, vCard, geo, phone, SMS, email,
  EMVCo payment, and text.
- Liquid Glass interface with torch toggle, copy/open actions, and local
  scan history.
