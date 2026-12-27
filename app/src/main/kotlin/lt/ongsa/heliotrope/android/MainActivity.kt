package lt.ongsa.heliotrope.android

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.MutableStateFlow
import lt.ongsa.heliotrope.android.ui.importer.IncomingSharePayload
import lt.ongsa.heliotrope.android.ui.importer.parseIncomingShareIntent
import lt.ongsa.heliotrope.android.ui.theme.HeliotropeTheme

class MainActivity : ComponentActivity() {
  private val incomingShareFlow = MutableStateFlow<IncomingSharePayload?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    parseIncomingShareIntent(intent)?.let { incomingShareFlow.value = it }

    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.auto(
        lightScrim = AndroidColor.TRANSPARENT,
        darkScrim = AndroidColor.TRANSPARENT,
      ),
      navigationBarStyle = SystemBarStyle.auto(
        lightScrim = AndroidColor.TRANSPARENT,
        darkScrim = AndroidColor.TRANSPARENT,
      ),
    )
    window.isNavigationBarContrastEnforced = false

    val app = application as HeliotropeApp
    setContent {
      val darkTheme = isSystemInDarkTheme()
      LaunchedEffect(darkTheme) {
        val barStyle = if (darkTheme) {
          SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        } else {
          SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        window.isNavigationBarContrastEnforced = false
      }

      HeliotropeTheme(darkTheme = darkTheme) {
        val share by incomingShareFlow.collectAsState()
        Surface(
          modifier = Modifier.fillMaxSize(),
          color = MaterialTheme.colorScheme.background,
        ) {
          MainNavigation(
            app = app,
            incomingShare = share,
            onConsumeIncomingShare = { incomingShareFlow.value = null },
            onReturnToShareCaller = { moveTaskToBack(true) },
          )
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    parseIncomingShareIntent(intent)?.let { incomingShareFlow.value = it }
  }
}
