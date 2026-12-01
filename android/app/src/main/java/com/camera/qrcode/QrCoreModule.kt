package com.camera.qrcode

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.io.File

class QrCoreModule(reactContext: ReactApplicationContext) :
    ReactContextBaseJavaModule(reactContext) {

    override fun getName(): String = "QrCore"

    @ReactMethod
    fun parsePayload(input: String, promise: Promise) {
        try {
            promise.resolve(QrCoreNative.nativeParse(input))
        } catch (error: Throwable) {
            promise.reject("QR_PARSE_FAILED", error)
        }
    }

    @ReactMethod
    fun scanImage(uriString: String, promise: Promise) {
        try {
            val bitmap = loadBitmap(Uri.parse(uriString))
                ?: throw IllegalStateException("Could not open image")
            val options = BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
                .build()
            BarcodeScanning.getClient(options)
                .process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { barcodes ->
                    val value = barcodes.firstOrNull()?.rawValue
                    if (!value.isNullOrEmpty()) {
                        promise.resolve(value)
                    } else {
                        resolveWithZxing(bitmap, promise)
                    }
                }
                .addOnFailureListener {
                    resolveWithZxing(bitmap, promise)
                }
        } catch (error: Throwable) {
            promise.reject("SCAN_IMAGE_FAILED", error)
        }
    }

    private fun loadBitmap(uri: Uri): Bitmap? {
        if (uri.scheme == "file") {
            val path = uri.path ?: return null
            return BitmapFactory.decodeFile(File(path).absolutePath)
        }
        return reactApplicationContext.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream)
        }
    }

    private fun resolveWithZxing(bitmap: Bitmap, promise: Promise) {
        try {
            val width = bitmap.width
            val height = bitmap.height
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            val source = RGBLuminanceSource(width, height, pixels)
            val binaryBitmap = BinaryBitmap(HybridBinarizer(source))
            val hints = mapOf(
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.POSSIBLE_FORMATS to listOf(
                    BarcodeFormat.QR_CODE,
                    BarcodeFormat.EAN_13,
                    BarcodeFormat.EAN_8,
                    BarcodeFormat.UPC_A,
                    BarcodeFormat.UPC_E,
                    BarcodeFormat.CODE_128,
                    BarcodeFormat.CODE_39,
                    BarcodeFormat.CODE_93,
                    BarcodeFormat.CODABAR,
                    BarcodeFormat.ITF,
                    BarcodeFormat.DATA_MATRIX,
                    BarcodeFormat.AZTEC,
                    BarcodeFormat.PDF_417,
                ),
            )
            val result = MultiFormatReader().decode(binaryBitmap, hints)
            val value = result.text
            if (value.isNullOrEmpty()) {
                promise.reject("NO_CODE_FOUND", "No code found in this image")
            } else {
                promise.resolve(value)
            }
        } catch (error: Throwable) {
            promise.reject("NO_CODE_FOUND", "No code found in this image")
        }
    }
}
