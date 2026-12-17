package ar.wss.castea

import android.app.Application
import android.content.Context
import androidx.annotation.StringRes

class CasteaApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        AppText.attach(this)
        container = AppContainer(this)
        // Cast is initialized lazily when a player or the TV sheet is opened. This keeps
        // cold starts fast on low-end phones and avoids blocking on Google Play Services.
    }
}


/**
 * Localized text for non-Composable code. When running JVM unit tests there is
 * no Android context, so callers pass the Spanish fallback string.
 */
object AppText {
    @Volatile
    private var context: Context? = null

    fun attach(context: Context) {
        this.context = context.applicationContext
    }

    fun get(@StringRes id: Int, fallback: String, vararg args: Any): String =
        context?.getString(id, *args) ?: fallback
}
