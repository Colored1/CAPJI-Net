package com.capji.netpulse.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.capji.netpulse.AppGraph
import com.capji.netpulse.R
import com.capji.netpulse.data.SiteBlockStore
import com.capji.netpulse.domain.block.BlockApp
import com.capji.netpulse.domain.block.SiteBlocker
import com.capji.netpulse.domain.model.Capability
import com.capji.netpulse.domain.model.ConnectionState
import com.capji.netpulse.domain.model.UiText
import com.capji.netpulse.domain.model.UiTextException
import com.capji.netpulse.ui.components.GlassCard
import kotlinx.coroutines.launch

private fun appName(a: BlockApp) = when (a) {
    BlockApp.TIKTOK -> "TikTok"
    BlockApp.YOUTUBE -> "YouTube"
    BlockApp.FACEBOOK -> "Facebook"
    BlockApp.INSTAGRAM -> "Instagram"
    BlockApp.SNAPCHAT -> "Snapchat"
    BlockApp.PUBG -> "PUBG Mobile"
    BlockApp.WHATSAPP -> "WhatsApp"
}

@Composable
fun SiteBlockerScreen(modifier: Modifier = Modifier, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val conn = AppGraph.repo.connection.value as? ConnectionState.Connected
    val host = conn?.info?.gateway ?: conn?.profile?.host ?: ""
    val canAutomate = conn != null && Capability.SITE_BLOCK in conn.info.capabilities
    var guided by remember { mutableStateOf(false) }
    val enforced = canAutomate && !guided

    var blocked by remember { mutableStateOf(SiteBlockStore.load(ctx, host)) }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun apply(domains: Set<String>, on: Boolean) {
        val next = if (on) blocked + domains else blocked - domains
        if (!enforced) { blocked = next; SiteBlockStore.save(ctx, host, next); return }
        scope.launch {
            busy = true
            val r = AppGraph.repo.setDomainsBlocked(domains, on)
            busy = false
            r.onSuccess { blocked = next; SiteBlockStore.save(ctx, host, next) }
                .onFailure { e ->
                    val t = (e as? UiTextException)?.text ?: UiText(raw = e.message ?: "error")
                    // only when the modem's menus really lack the feature do we switch to the copyable list
                    if (t.id == R.string.err_feature_missing) { guided = true; blocked = next; SiteBlockStore.save(ctx, host, next) }
                    AppGraph.toast(t)
                }
        }
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, stringResource(R.string.cd_back)) }
            Text(stringResource(R.string.site_title), style = MaterialTheme.typography.headlineSmall)
        }

        GlassCard(Modifier.fillMaxWidth(), accent = if (enforced) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary) {
            Text(stringResource(if (enforced) R.string.site_mode_router else R.string.site_mode_guided), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(if (enforced) R.string.site_mode_router_desc else R.string.site_mode_guided_desc),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!enforced && blocked.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                            .setPrimaryClip(ClipData.newPlainText("domains", blocked.sorted().joinToString("\n")))
                        AppGraph.toast(UiText(R.string.site_copied))
                    }) { Text(stringResource(R.string.site_copy)) }
                    OutlinedButton(onClick = { runCatching { com.capji.netpulse.ui.util.Contact.open(ctx, "http://$host") } }) {
                        Text(stringResource(R.string.open_router_page))
                    }
                }
            }
        }

        GlassCard(Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = input, onValueChange = { input = it }, singleLine = true,
                label = { Text(stringResource(R.string.site_domain_hint)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Button(
                enabled = !busy && SiteBlocker.normalize(input) != null,
                onClick = { SiteBlocker.normalize(input)?.let { apply(setOf(it), true); input = "" } },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.site_block_btn)) }
        }

        GlassCard(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.site_apps), style = MaterialTheme.typography.titleMedium)
            BlockApp.entries.forEach { app ->
                val on = SiteBlocker.isAppBlocked(app, blocked)
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(appName(app), Modifier.weight(1f))
                    Switch(checked = on, enabled = !busy, onCheckedChange = { apply(app.domains.toSet(), it) })
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.site_apps_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        val appDomains = SiteBlocker.domainsOf(BlockApp.entries)
        val custom = (blocked - appDomains).sorted()
        if (custom.isNotEmpty()) {
            GlassCard(Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.site_custom_list), style = MaterialTheme.typography.titleMedium)
                custom.forEach { d ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(d, Modifier.weight(1f))
                        IconButton(enabled = !busy, onClick = { apply(setOf(d), false) }) { Icon(Icons.Filled.Close, stringResource(R.string.cd_remove)) }
                    }
                }
            }
        }
    }
}
