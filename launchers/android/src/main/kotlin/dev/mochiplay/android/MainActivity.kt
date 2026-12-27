package dev.mochiplay.android

import android.app.Application
import android.content.res.Configuration
import android.media.AudioManager
import android.view.ViewTreeObserver
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.core.view.WindowCompat
import dev.mochiplay.app.AndroidPlatform
import dev.mochiplay.app.AndroidPlatformOwner
import dev.mochiplay.app.AppStore
import dev.mochiplay.app.MochiPlayApp
import dev.mochiplay.app.prepareLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/** The service and all Activity instances use one queue for the lifetime of this process. */
class MochiApplication : Application(), AndroidPlatformOwner {
    override val platform by lazy { AndroidPlatform(this) }
    private val appStore = lazy {
        val root = platform.filesDir
        runBlocking(Dispatchers.IO) { prepareLanguage(root) }
        AppStore(platform, builtInProvider(root)).also(platform::connect)
    }
    override val store by appStore

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (appStore.isInitialized()) store.refreshSystemLanguage()
    }

    override fun onTerminate() {
        if (appStore.isInitialized()) store.close()
        super.onTerminate()
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        volumeControlStream = AudioManager.STREAM_MUSIC
        val app = application as MochiApplication
        app.platform.attach(this)
        val store = app.store
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (store.back()) return
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        })
        setContent {
            MochiPlayApp(store)
            if (store.showPlayer && store.current != null) {
                DisposableEffect(window) {
                    val bars = WindowCompat.getInsetsController(window, window.decorView)
                    val status = bars.isAppearanceLightStatusBars
                    val navigation = bars.isAppearanceLightNavigationBars
                    // A sheet restores the app theme's bars after its exit animation. The artwork
                    // remains dark until the player itself closes, even with the light theme.
                    val observer = window.decorView.viewTreeObserver
                    val playerBars = ViewTreeObserver.OnPreDrawListener {
                        if (bars.isAppearanceLightStatusBars) bars.isAppearanceLightStatusBars = false
                        if (bars.isAppearanceLightNavigationBars) bars.isAppearanceLightNavigationBars = false
                        true
                    }
                    observer.addOnPreDrawListener(playerBars)
                    onDispose {
                        if (observer.isAlive) observer.removeOnPreDrawListener(playerBars)
                        bars.isAppearanceLightStatusBars = status
                        bars.isAppearanceLightNavigationBars = navigation
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        (application as MochiApplication).store.refreshSystemLanguage()
    }

    override fun onStop() {
        (application as MochiApplication).store.rememberPlayback()
        super.onStop()
    }

    override fun onDestroy() {
        (application as MochiApplication).platform.detach(this)
        super.onDestroy()
    }
}
