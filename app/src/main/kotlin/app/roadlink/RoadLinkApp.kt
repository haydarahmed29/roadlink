package app.roadlink

import android.app.Application
import android.os.Build
import app.roadlink.data.ChannelRepository
import app.roadlink.data.KeystoreSecretBox
import app.roadlink.data.SecretBox
import app.roadlink.data.SettingsRepository
import app.roadlink.data.store
import app.roadlink.radio.RadioController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Hand-written dependency graph. The app has a handful of singletons, so a framework would only add build time. */
class AppContainer(app: Application, box: SecretBox = KeystoreSecretBox()) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings = SettingsRepository(app)
    val channels = ChannelRepository(app.store, box)
    val radio = RadioController(app)

    init {
        scope.launch {
            settings.settings.collect { radio.applySettings(it.copy(displayName = it.displayName.ifBlank { Build.MODEL })) }
        }
    }
}

open class RoadLinkApp : Application() {
    open val container by lazy { AppContainer(this) }
}
