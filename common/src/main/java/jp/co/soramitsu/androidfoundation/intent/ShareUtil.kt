package jp.co.soramitsu.androidfoundation.intent

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlin.system.exitProcess

fun Context.restartApplication() {
    val launcher = packageManager.getLaunchIntentForPackage(packageName)?.component ?: return
    startActivity(Intent.makeRestartActivityTask(launcher))
    // The PIN flow restarts the process to discard the previous account's in-memory state.
    exitProcess(0)
}

object ShareUtil {
    private fun Context.choose(intent: Intent, title: String) {
        val chooser = Intent.createChooser(intent, title)
        if (this !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(chooser)
    }

    fun shareText(c: Context, title: String, body: String) {
        c.choose(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, body), title)
    }

    private fun attachment(file: Uri, type: String): Intent = Intent(Intent.ACTION_SEND).apply {
        this.type = type
        putExtra(Intent.EXTRA_STREAM, file)
        clipData = ClipData.newRawUri(null, file)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    fun shareFile(context: Context, title: String, file: Uri) {
        val type = context.contentResolver.getType(file) ?: "application/octet-stream"
        context.choose(attachment(file, type), title)
    }

    fun shareImageFile(context: Context, title: String, file: Uri, description: String) {
        context.choose(attachment(file, "image/*").putExtra(Intent.EXTRA_TEXT, description), title)
    }

    fun sendEmail(context: Context, targetEmail: String, title: String) {
        val email = Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", targetEmail, null))
        context.choose(email.putExtra(Intent.EXTRA_EMAIL, arrayOf(targetEmail)), title)
    }
}
