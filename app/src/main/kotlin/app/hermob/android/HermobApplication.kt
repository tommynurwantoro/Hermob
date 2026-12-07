package app.hermob.android

import android.app.Application
import androidx.room.Room
import app.hermob.android.data.AppSettings
import app.hermob.android.data.ChatStore
import app.hermob.android.data.MediaFiles
import app.hermob.android.data.Notifier
import app.hermob.android.data.OutgoingFiles
import app.hermob.android.data.ConnectionStore
import app.hermob.android.data.db.HermobDatabase
import app.hermob.core.model.ConnectionId
import app.hermob.android.data.GatewayRepository
import app.hermob.android.data.NetworkMonitor
import app.hermob.android.security.SecretBox
import app.hermob.core.network.ClientInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

class HermobApplication : Application() {
    /** Manual wiring while the graph is this small. Replace with Hilt when it stops being obvious. */
    val container: AppContainer by lazy { AppContainer(this) }
}

class AppContainer(app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // System trust store only. No custom trust manager, no hostname verifier, no logging interceptor.
    val okHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    val store = ConnectionStore(File(app.noBackupFilesDir, "connections.bin"), SecretBox("hermob.connections.v1"))

    val network = NetworkMonitor(app)

    val repository = GatewayRepository(okHttp, store, appScope, ClientInfo("hermob", BuildConfig.VERSION_NAME), network)

    val settings = AppSettings(app)
    val notifier = Notifier(app, settings)
    val media = MediaFiles(app, repository)
    val outgoing = OutgoingFiles(app)

    init {
        // Every profile link feeds the notifier for as long as the process lives.
        repository.onLinkCreated = { link ->
            appScope.launch { link.events.collect { notifier.onEvent(link.connectionId, link.profile.name, it) } }
        }
    }

    /**
     * Chat cache and the pending-submission ledger. App-private storage, excluded from backup by
     * the manifest. Version 3 is the baseline with an exported schema: versions 1 and 2 only ever
     * existed in pre-release debug builds and are wiped. From here on every schema change needs
     * a written migration, because the ledger of messages still owed to the gateway lives here.
     */
    val database: HermobDatabase = Room.databaseBuilder(app, HermobDatabase::class.java, "hermob.db")
        .fallbackToDestructiveMigrationFrom(dropAllTables = true, 1, 2)
        .build()

    fun chatStore(id: ConnectionId, profile: String) = ChatStore(database.dao(), id, profile)
}
