package jp.co.soramitsu.androidfoundation.phone

import android.content.ClipData
import android.content.ClipboardManager

class BasicClipboardManager(private val clipboardManager: ClipboardManager) {
    fun getFromClipboard(): String? {
        val clip = clipboardManager.primaryClip ?: return null
        if (clip.itemCount == 0 || !clip.description.hasMimeType("text/*")) return null
        return clip.getItemAt(0).text?.toString()
    }

    fun addToClipboard(text: String, label: String = "soramitsu") {
        clipboardManager.setPrimaryClip(ClipData.newPlainText(label, text))
    }
}
