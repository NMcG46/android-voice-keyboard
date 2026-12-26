// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.ocr

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout

/** Camera text scanning is left out of this keyboard. The empty view keeps the shared layouts unchanged. */
class OcrCameraView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    interface OcrViewListener {
        fun onOcrTextExtracted(lines: List<String>)
        fun onCloseOcr()
    }

    fun setListener(listener: OcrViewListener) = Unit
    fun startCamera() = Unit
    fun stopCamera() = Unit
    fun release() = Unit
}
