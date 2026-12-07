package app.hermob.android

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.browser.customtabs.CustomTabsServiceConnection
import androidx.browser.customtabs.CustomTabsSession
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.hermob.android.data.AppSettings
import app.hermob.android.data.Notifier
import app.hermob.android.ui.AppViewModel
import app.hermob.android.ui.HermobRoot
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val viewModel: AppViewModel by viewModels()

    /**
     * While the sign-in tab is on screen this activity is stopped, and Android freezes a process
     * with nothing visible after a few seconds. A frozen process cannot answer the loopback
     * redirect, so the browser would hang on "Sign in". A Custom Tabs session makes the browser
     * bind back to this app, which keeps the process at foreground importance for that time.
     */
    private var tabsSession: CustomTabsSession? = null
    private var tabsBound = false
    /** A sign-in page waiting for the browser to answer the bind. */
    private var pendingSignIn: String? = null
    private val tabsConnection = object : CustomTabsServiceConnection() {
        override fun onCustomTabsServiceConnected(name: ComponentName, client: CustomTabsClient) {
            client.warmup(0)
            tabsSession = client.newSession(null)
            pendingSignIn?.let { url ->
                pendingSignIn = null
                openSignInPage(url)
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            tabsSession = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val theme by viewModel.theme.collectAsState()
            val dark = when (theme) {
                AppSettings.Theme.SYSTEM -> isSystemInDarkTheme()
                AppSettings.Theme.LIGHT -> false
                AppSettings.Theme.DARK -> true
            }
            // The bars follow the theme picked in the app, not only the system one.
            androidx.compose.runtime.SideEffect {
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            app.hermob.android.ui.HermobTheme(dark) {
                HermobRoot(viewModel)
            }
        }
        if (savedInstanceState == null) openChatFrom(intent)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.openInBrowser.collect(::startSignInPage)
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // A newer sign-in may already be running when an older one reports its end.
                viewModel.signInEnded.collect { if (!viewModel.signingIn) releaseBrowser() }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openChatFrom(intent)
    }

    /** A notification tap. The extras name one exact chat, and the view model checks them again. */
    private fun openChatFrom(intent: Intent?) {
        if (intent?.action != Notifier.ACTION_OPEN_CHAT) return
        val connection = intent.getStringExtra(Notifier.EXTRA_CONNECTION) ?: return
        val profile = intent.getStringExtra(Notifier.EXTRA_PROFILE) ?: return
        val session = intent.getStringExtra(Notifier.EXTRA_SESSION) ?: return
        viewModel.openFromNotification(connection, profile, session, intent.getBooleanExtra(Notifier.EXTRA_READ_ONLY, true))
    }

    override fun onStart() {
        super.onStart()
        (application as HermobApplication).container.notifier.appVisible = true
    }

    override fun onStop() {
        (application as HermobApplication).container.notifier.appVisible = false
        super.onStop()
    }

    override fun onDestroy() {
        releaseBrowser()
        super.onDestroy()
    }

    /**
     * The browser is bound only for a sign-in, which is rare. Binding it at every start woke the
     * browser's process each time the app was opened.
     */
    private fun startSignInPage(url: String) {
        if (tabsSession != null) return openSignInPage(url)
        pendingSignIn = url
        if (!tabsBound) {
            val browser = CustomTabsClient.getPackageName(this, null)
            tabsBound = browser != null && CustomTabsClient.bindCustomTabsService(this, browser, tabsConnection)
        }
        if (!tabsBound) {
            pendingSignIn = null
            return viewModel.signInUnavailable()
        }
        lifecycleScope.launch {
            kotlinx.coroutines.delay(BROWSER_BIND_WAIT_MS)
            if (pendingSignIn == url) {
                pendingSignIn = null
                viewModel.signInUnavailable()
            }
        }
    }

    private fun releaseBrowser() {
        pendingSignIn = null
        tabsSession = null
        if (tabsBound) {
            tabsBound = false
            unbindService(tabsConnection)
        }
    }

    private companion object {
        const val BROWSER_BIND_WAIT_MS = 5_000L
    }

    /** The password is typed into the server's own page in the browser, never into this app. */
    private fun openSignInPage(url: String) {
        val session = tabsSession
        if (session == null) {
            // No browser with Custom Tabs support answered. Without the session the redirect cannot be received.
            viewModel.signInUnavailable()
            return
        }
        try {
            CustomTabsIntent.Builder(session).setShowTitle(true).build().launchUrl(this, url.toUri())
        } catch (e: ActivityNotFoundException) {
            viewModel.signInUnavailable()
        }
    }
}
