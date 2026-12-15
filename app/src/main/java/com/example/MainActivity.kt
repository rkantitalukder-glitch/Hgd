package com.example

import android.content.ComponentCallbacks2
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.engine.AutomationViewModel
import com.example.ui.MetaAutoProApp
import com.example.ui.theme.MetaAutoProTheme

class MainActivity : ComponentActivity() {
  private val appViewModel: AutomationViewModel by viewModels()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (!BuildConfig.DEBUG && !Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) {
      runCatching { WebView.setWebContentsDebuggingEnabled(false) }
    }
    lifecycle.addObserver(
      LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_RESUME) {
          appViewModel.onAppResumed()
        }
      }
    )
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
    )
    setContent {
      MetaAutoProTheme {
        MetaAutoProApp(viewModel = appViewModel)
      }
    }
  }

  override fun onTrimMemory(level: Int) {
    super.onTrimMemory(level)
    appViewModel.onTrimMemory(level)
  }

  override fun onLowMemory() {
    super.onLowMemory()
    appViewModel.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
  }
}
