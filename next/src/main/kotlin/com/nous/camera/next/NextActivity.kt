package com.nous.camera.next

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.felipeserver.nous.designsystem.foundation.NousSpacing
import com.felipeserver.nous.designsystem.foundation.NousTheme

class NextActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { NousTheme { FoundationScreen() } }
    }
}

// Product-specific layout, shared NOUS theme and typography. No custom control.
@Composable
internal fun FoundationScreen() {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.fillMaxSize().safeDrawingPadding()
                .verticalScroll(rememberScrollState()).padding(NousSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(NousSpacing.md),
        ) {
            Text(stringResource(R.string.lab_status), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.lab_title), style = MaterialTheme.typography.headlineLarge)
            Text(stringResource(R.string.lab_subtitle), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.lab_description), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.lab_offline), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Preview(name = "Foundation light", showBackground = true)
@Composable private fun LightPreview() = NousTheme(darkTheme = false) { FoundationScreen() }

@Preview(name = "Foundation dark", showBackground = true)
@Composable private fun DarkPreview() = NousTheme(darkTheme = true) { FoundationScreen() }
