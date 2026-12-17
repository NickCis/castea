package ar.wss.castea.core

import android.content.Context
import android.content.Intent

fun shareDiagnostics(context: Context, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "Diagnóstico Castea")
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(intent, "Compartir diagnóstico"))
}
