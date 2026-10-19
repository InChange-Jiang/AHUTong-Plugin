package com.example.helloplugin

import android.content.Context
import android.view.View
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.ahu.ahutong.core.plugin.AhuPlugin
import com.ahu.ahutong.core.plugin.PluginCapability
import com.ahu.ahutong.core.plugin.PluginHostServices
import com.ahu.ahutong.core.plugin.PluginIcon
import com.ahu.ahutong.core.plugin.PluginMeta

/** Minimal sample plugin: proves the whole developer workflow end to end. */
class HelloPlugin : AhuPlugin {

    override val meta = PluginMeta(
        id = "hello_plugin",
        title = "Hello Plugin",
        summary = "Template sample plugin",
        icon = PluginIcon.Resource(0),
        tint = 0xFF607D8B,
        version = "1.0.0",
        author = "example"
    )

    override val capabilities: Set<PluginCapability> = emptySet()

    override fun createContentView(context: Context, host: PluginHostServices): View =
        ComposeView(context).apply {
            setContent { HelloScreen(host) }
        }

    override fun onDestroy() {}
}

@Composable
private fun HelloScreen(host: PluginHostServices) {
    var count by remember { mutableIntStateOf(0) }
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Hello from a runtime plugin", style = MaterialTheme.typography.headlineSmall)
        Text(
            "host theme dark = " + host.themeTokens().isDark,
            style = MaterialTheme.typography.bodyMedium
        )
        Button(onClick = { count++ }) { Text("Tapped " + count + " times") }
    }
}
