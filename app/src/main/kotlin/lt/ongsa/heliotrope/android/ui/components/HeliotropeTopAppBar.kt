package lt.ongsa.heliotrope.android.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import lt.ongsa.heliotrope.android.ui.theme.TactileIconButton

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HeliotropeTopAppBar(
  title: @Composable () -> Unit,
  scrollBehavior: TopAppBarScrollBehavior,
  onBack: (() -> Unit)? = null,
  actions: @Composable RowScope.() -> Unit = {},
) {
  Column {
    TopAppBar(
      scrollBehavior = scrollBehavior,
      colors = TopAppBarDefaults.topAppBarColors(
        containerColor = MaterialTheme.colorScheme.background,
        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
      ),
      navigationIcon = {
        if (onBack != null) {
          TactileIconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
          }
        }
      },
      title = title,
      actions = actions,
    )
    HorizontalDivider(
      color = MaterialTheme.colorScheme.outline.copy(
        alpha = 0.24f * scrollBehavior.state.overlappedFraction,
      ),
    )
  }
}
