/*
This file is part of the SORA network and Polkaswap app.

Copyright (c) 2020, 2021, Polka Biome Ltd. All rights reserved.
SPDX-License-Identifier: Apache-2.0

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    https://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

package jp.co.soramitsu.common.util

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import com.google.zxing.ReaderException
import com.google.zxing.WriterException
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.decoder.Decoder
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.detector.Detector

class QrCodeGenerator(
    private val firstColor: Int,
) {

    companion object {
        private const val RECEIVE_QR_SCALE_SIZE = 1024
    }

    // Receive and Request run encoding off the main thread. Some valid QR patterns confuse
    // the camera detector even before scaling. Keep the original pattern whenever readable.
    private fun receiveCode(input: String): BitMatrix {
        fun encode(level: ErrorCorrectionLevel) = MultiFormatWriter().encode(
            input, BarcodeFormat.QR_CODE, RECEIVE_QR_SCALE_SIZE, RECEIVE_QR_SCALE_SIZE,
            mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.ERROR_CORRECTION to level),
        )

        fun BitMatrix.readsBack(): Boolean = try {
            val sampled = Detector(this).detect(mapOf(DecodeHintType.TRY_HARDER to true)).bits
            Decoder().decode(sampled).text == input
        } catch (_: ReaderException) {
            false
        }

        val original = encode(ErrorCorrectionLevel.L)
        if (original.readsBack()) return original
        // M changes the pattern and adds redundancy. A large payload may fit only at L.
        val alternate = try {
            encode(ErrorCorrectionLevel.M)
        } catch (_: WriterException) {
            return original
        }
        return if (alternate.readsBack()) alternate else original
    }

    fun generateQrBitmap(input: String, backgroundColor: Int = Color.WHITE): Bitmap {
        val result = receiveCode(input)
        val w = result.width
        val h = result.height
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val offset = y * w
            for (x in 0 until w) {
                pixels[offset + x] = if (result[x, y]) firstColor else backgroundColor
            }
        }
        val bitmap = androidx.core.graphics.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, RECEIVE_QR_SCALE_SIZE, 0, 0, w, h)
        return bitmap
    }
}
