package com.camera.qrcode

object QrCoreNative {

    init {
        System.loadLibrary("qr_jni")
    }

    external fun nativeParse(input: String): String
}
