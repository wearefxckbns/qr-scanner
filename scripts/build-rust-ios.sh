#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

rustup target add aarch64-apple-ios aarch64-apple-ios-sim x86_64-apple-ios

cargo build --manifest-path rust/qr-core/Cargo.toml --release --target aarch64-apple-ios
cargo build --manifest-path rust/qr-core/Cargo.toml --release --target aarch64-apple-ios-sim
cargo build --manifest-path rust/qr-core/Cargo.toml --release --target x86_64-apple-ios

mkdir -p ios/QrScanner/Libraries
cp rust/qr-core/target/aarch64-apple-ios/release/libqr_core.a ios/QrScanner/Libraries/
