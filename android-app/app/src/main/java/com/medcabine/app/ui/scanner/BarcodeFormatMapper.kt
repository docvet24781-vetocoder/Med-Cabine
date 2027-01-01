package com.medcabine.app.ui.scanner

import com.google.mlkit.vision.barcode.common.Barcode

/**
 * Converts ML Kit's numeric format constants to the stable identifiers stored by Med-Cabine.
 * Unknown and newly introduced ML Kit formats remain explicitly marked as UNKNOWN.
 */
object BarcodeFormatMapper {
    /**
     * Formats explicitly enabled in the CameraX/ML Kit scanner. Keep this list in one
     * place so supported persisted formats and the live scanner configuration cannot drift.
     */
    fun supportedMlKitFormats(): IntArray = intArrayOf(
        Barcode.FORMAT_EAN_8,
        Barcode.FORMAT_EAN_13,
        Barcode.FORMAT_UPC_A,
        Barcode.FORMAT_UPC_E,
        Barcode.FORMAT_CODE_128,
        Barcode.FORMAT_CODE_39,
        Barcode.FORMAT_ITF,
        Barcode.FORMAT_CODABAR,
        Barcode.FORMAT_QR_CODE,
        Barcode.FORMAT_DATA_MATRIX,
        Barcode.FORMAT_PDF417,
        Barcode.FORMAT_AZTEC
    )

    fun toProductCodeFormat(mlKitFormat: Int): String = when (mlKitFormat) {
        Barcode.FORMAT_EAN_8 -> "EAN_8"
        Barcode.FORMAT_EAN_13 -> "EAN_13"
        Barcode.FORMAT_UPC_A -> "UPC_A"
        Barcode.FORMAT_UPC_E -> "UPC_E"
        Barcode.FORMAT_CODE_128 -> "CODE_128"
        Barcode.FORMAT_CODE_39 -> "CODE_39"
        Barcode.FORMAT_ITF -> "ITF"
        Barcode.FORMAT_CODABAR -> "CODABAR"
        Barcode.FORMAT_QR_CODE -> "QR_CODE"
        Barcode.FORMAT_DATA_MATRIX -> "DATA_MATRIX"
        Barcode.FORMAT_PDF417 -> "PDF_417"
        Barcode.FORMAT_AZTEC -> "AZTEC"
        else -> "UNKNOWN"
    }
}

data class ScannedProductCode(
    val value: String,
    val format: String
)
