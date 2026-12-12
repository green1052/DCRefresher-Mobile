package com.green1052.dcinside

import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.ChevronForward
import top.yukonga.miuix.kmp.icon.extended.Search
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.window.WindowDialog
import java.lang.ref.WeakReference

class SettingsActivity : ComponentActivity() {
    private var query by mutableStateOf("")
    private val expanded = mutableStateListOf<String>()
    private var revision by mutableIntStateOf(0)
    private var edits by mutableIntStateOf(0)
    private var prefs: SharedPreferences? = null
    private var dialog by mutableStateOf<Dialog?>(null)
    // 원격 apply()마다 대상 앱이 종료되므로 텍스트 입력은 일시정지/갱신 시 일괄 기록.
    private val pendingText = HashMap<String, String>()
    private var appIcon: ImageBitmap? = null

    private class Dialog(val message: String, val confirm: String? = null, val onConfirm: () -> Unit = {})

    companion object : XposedServiceHelper.OnServiceListener {
        @Volatile private var service: XposedService? = null
        @Volatile private var current = WeakReference<SettingsActivity>(null)
        private const val STATE_QUERY = "query"
        private const val STATE_EXPANDED = "expanded"
        private val OK_COLOR = Color(0xFF30A46C)
        private val ERROR_COLOR = Color(0xFFE5484D)

        init {
            XposedServiceHelper.registerListener(this)
        }

        override fun onServiceBind(service: XposedService) {
            this.service = service
            onVisible { it.refresh() }
        }

        override fun onServiceDied(service: XposedService) {
            if (this.service != service) return
            this.service = null
            onVisible { it.refresh() }
        }

        private fun onVisible(f: (SettingsActivity) -> Unit) {
            val a = current.get() ?: return
            a.runOnUiThread { if (!a.isDestroyed) f(a) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.let { s ->
            query = s.getString(STATE_QUERY).orEmpty()
            s.getStringArrayList(STATE_EXPANDED)?.let(expanded::addAll)
        }
        enableEdgeToEdge()
        setContent {
            MiuixTheme(controller = remember { ThemeController(ColorSchemeMode.System) }) { Screen() }
        }
        current = WeakReference(this)
        refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_QUERY, query)
        outState.putStringArrayList(STATE_EXPANDED, ArrayList(expanded))
    }

    override fun onPause() {
        super.onPause()
        flushText()
    }

    private fun flushText() {
        val p = prefs
        if (p != null && pendingText.isNotEmpty()) p.edit { pendingText.forEach { (k, v) -> putString(k, v) } }
        pendingText.clear()
    }

    private fun refresh() {
        flushText()
        prefs = runCatching { service?.getRemotePreferences(PREFS_KEY) }.getOrNull()
        revision++
    }

    private fun icon(): ImageBitmap? {
        appIcon?.let { return it }
        return runCatching {
            val d = packageManager.getApplicationIcon(TARGET_PACKAGE)
            d.toBitmap(d.intrinsicWidth.takeIf { it > 0 } ?: 96, d.intrinsicHeight.takeIf { it > 0 } ?: 96).asImageBitmap()
        }.getOrNull()?.also { appIcon = it }
    }

    @Composable
    private fun Screen() {
        val rev = revision
        val p = prefs
        val scroll = MiuixScrollBehavior()
        Scaffold(
            topBar = {
                TopAppBar(title = getString(R.string.app_name), subtitle = getString(R.string.app_description), scrollBehavior = scroll)
            },
        ) { padding ->
            LazyColumn(
                Modifier.fillMaxHeight().nestedScroll(scroll.nestedScrollConnection),
                contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp),
            ) {
                item { Status(rev) }
                item { AppCard(rev) }
                item { SearchField() }
                if (p == null) {
                    item { Note(getString(R.string.settings_no_service)) }
                } else {
                    val q = query.trim()
                    val groups = patchGroups.mapNotNull { g ->
                        val patches = g.patches.filter { q.isEmpty() || it.title.contains(q, true) || it.summary.contains(q, true) }
                        if (patches.isEmpty()) null else g to patches
                    }
                    if (groups.isEmpty()) item { Note(getString(R.string.settings_no_match, q)) }
                    items(groups, key = { it.first.title }) { (group, patches) -> GroupCard(p, group, patches, rev) }
                }
                item { Footer() }
            }
        }
        dialog?.let { d ->
            WindowDialog(show = true, summary = d.message, onDismissRequest = { dialog = null }) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (d.confirm != null) TextButton(getString(R.string.cancel), { dialog = null }, Modifier.weight(1f))
                    TextButton(
                        d.confirm ?: getString(R.string.ok),
                        onClick = {
                            dialog = null
                            d.onConfirm()
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                }
            }
        }
    }

    @Composable
    private fun Status(rev: Int) {
        val info = remember(rev) {
            service?.let { runCatching { "${it.frameworkName} ${it.frameworkVersion}, API ${it.apiVersion}" }.getOrNull() }
        }
        Card(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            BasicComponent(
                title = getString(if (info != null) R.string.settings_framework_connected else R.string.settings_framework_disconnected),
                summary = info ?: getString(R.string.settings_enable_module),
                startAction = { Dot(if (info != null) OK_COLOR else ERROR_COLOR) },
            )
        }
    }

    @Composable
    private fun AppCard(rev: Int) {
        val s = service ?: return
        val pkg = remember(rev) { runCatching { packageManager.getPackageInfo(TARGET_PACKAGE, 0) }.getOrNull() }
        val inScope = remember(rev) { runCatching { TARGET_PACKAGE in s.scope }.getOrDefault(false) }
        val running = remember(rev) { runCatching { s.runningTargets.any { it.processName == TARGET_PACKAGE } }.getOrDefault(false) }
        val bitmap = remember(rev) { icon() }
        Card(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            BasicComponent(
                title = TARGET_NAME,
                summary = listOfNotNull(
                    pkg?.versionName?.let { getString(R.string.settings_version, it) } ?: getString(R.string.settings_not_installed),
                    getString(if (inScope) R.string.settings_in_scope else R.string.settings_not_in_scope),
                    getString(R.string.settings_running).takeIf { running },
                ).joinToString(", ") + "\n" + getString(R.string.settings_restart_note),
                startAction = {
                    bitmap?.let { Image(it, null, Modifier.padding(end = 14.dp).size(44.dp)) }
                },
                endActions = { Dot(if (inScope) OK_COLOR else ERROR_COLOR) },
            )
            if (!inScope && pkg != null) Button(
                onClick = {
                    s.requestScope(listOf(TARGET_PACKAGE), object : XposedService.OnScopeEventListener {
                        override fun onScopeRequestApproved(approved: List<String>) = onVisible { it.refresh() }
                        override fun onScopeRequestFailed(message: String) = onVisible { it.dialog = Dialog(it.getString(R.string.settings_scope_failed, message)) }
                    })
                },
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) { Text(getString(R.string.settings_add_scope), color = MiuixTheme.colorScheme.onPrimary) }
        }
    }

    @Composable
    private fun SearchField() {
        TextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            label = getString(R.string.settings_search),
            useLabelAsPlaceholder = true,
            singleLine = true,
            leadingIcon = {
                Icon(MiuixIcons.Search, null, Modifier.padding(start = 14.dp, end = 6.dp), tint = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            },
        )
    }

    @Composable
    private fun GroupCard(p: SharedPreferences, group: PatchGroup, patches: List<Patch>, rev: Int) {
        val id = group.title
        val open = query.isNotBlank() || id in expanded
        val on = run {
            edits
            group.patches.count { p.getBoolean(it.key, it.default) }
        }
        val arrow by animateFloatAsState(if (open) 90f else 0f, label = "arrow")
        Card(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            BasicComponent(
                title = group.title,
                summary = getString(R.string.settings_group_count, on, group.patches.size),
                onClick = { if (!expanded.remove(id)) expanded += id },
                onClickLabel = getString(if (open) R.string.settings_collapse else R.string.settings_expand),
                endActions = {
                    Icon(MiuixIcons.ChevronForward, null, Modifier.rotate(arrow), tint = MiuixTheme.colorScheme.onSurfaceVariantActions)
                },
            )
            AnimatedVisibility(open) {
                Column { patches.forEach { PatchRow(p, it, rev) } }
            }
        }
    }

    @Composable
    private fun PatchRow(p: SharedPreferences, patch: Patch, rev: Int) {
        val on = run { edits; p.getBoolean(patch.key, patch.default) }
        SwitchPreference(
            checked = on,
            onCheckedChange = {
                p.edit { putBoolean(patch.key, it) }
                edits++
            },
            title = patch.title,
            summary = patch.summary.ifEmpty { null },
        )
        AnimatedVisibility(on && patch.options.isNotEmpty()) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(16.dp)).background(MiuixTheme.colorScheme.surfaceContainerHigh)
                    .padding(vertical = 4.dp),
            ) {
                for (opt in patch.options) when (val def = opt.default) {
                    is Boolean -> {
                        val checked = run { edits; p.getBoolean(opt.key, def) }
                        SwitchPreference(
                            checked = checked,
                            onCheckedChange = {
                                p.edit { putBoolean(opt.key, it) }
                                edits++
                            },
                            title = opt.title,
                        )
                    }
                    is String -> {
                        var text by remember(opt.key, rev) { mutableStateOf(pendingText[opt.key] ?: p.getString(opt.key, def).orEmpty()) }
                        Text(
                            opt.title,
                            Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 6.dp),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.footnote1,
                        )
                        TextField(
                            value = text,
                            onValueChange = {
                                text = it
                                pendingText[opt.key] = it
                            },
                            modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                            singleLine = true,
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun Footer() {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(
                getString(R.string.settings_app_info),
                onClick = { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$TARGET_PACKAGE".toUri())) },
                modifier = Modifier.weight(1f),
            )
            TextButton(
                getString(R.string.settings_reset),
                onClick = {
                    val p = prefs ?: return@TextButton
                    dialog = Dialog(getString(R.string.settings_reset_confirm, TARGET_NAME), getString(R.string.settings_reset_action)) {
                        pendingText.clear()
                        // clear() 대신 키별 remove: 원격 리스너 알림 보장.
                        p.edit { p.all.keys.forEach { remove(it) } }
                        revision++
                    }
                },
                modifier = Modifier.weight(1f),
            )
        }
    }

    @Composable
    private fun Note(text: String) {
        Text(
            text,
            Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
            color = MiuixTheme.colorScheme.onBackgroundVariant,
            style = MiuixTheme.textStyles.body2,
        )
    }

    @Composable
    private fun Dot(color: Color) {
        Box(Modifier.padding(end = 14.dp).size(10.dp).clip(CircleShape).background(color))
    }
}
