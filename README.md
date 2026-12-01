# QR Scanner

Native QR scanner built with React Native + TypeScript, a Kotlin Android bridge, a Swift iOS bridge, and a Rust core.

v1.0.2

## Features

- Camera scanning for QR codes and common barcodes
- Payload parsing in Rust: URL, Wi-Fi, vCard, geo, phone, SMS, email, EMVCo payment, and text
- Liquid Glass interface with blur, translucency, highlights, and shadows
- Torch toggle, copy/open actions, and local scan history

## Android

Install dependencies, build the Rust core, then run the app:

```bash
npm install
bash scripts/build-rust-android.sh
npm run android
```

GitHub Actions can also build a debug APK from `.github/workflows/build.yml`.

## iOS

iOS requires a Mac with Xcode:

```bash
npm install
bash scripts/build-rust-ios.sh
cd ios && pod install && cd ..
npm run ios
```

## Rust core

```bash
cargo test --manifest-path rust/qr-core/Cargo.toml
```
