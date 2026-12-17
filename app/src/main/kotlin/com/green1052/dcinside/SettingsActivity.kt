package com.green1052.dcinside

import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.net.toUri
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.lang.ref.WeakReference

class SettingsActivity : ComponentActivity() {
    private var revision by mutableIntStateOf(0)
    private var edits by mutableIntStateOf(0)
    private var prefs: SharedPreferences? = null
    private var dialog by mutableStateOf<Dialog?>(null)
    // 원격 apply()마다 대상 앱이 종료되므로 텍스트 입력은 일시정지/갱신 시 일괄 기록.
    private val pendingText = HashMap<String, String>()

    private class Dialog(val message: String, val confirm: String? = null, val onConfirm: () -> Unit = {})

    companion object : XposedServiceHelper.OnServiceListener {
        @Volatile private var service: XposedService? = null
        @Volatile private var current = WeakReference<SettingsActivity>(null)
        private val COLOR_PRESETS = listOf(0xFFFF0000, 0xFFE8645F, 0xFFF76B15, 0xFF30A46C, 0xFF6495ED, 0xFF8E4EC6, 0xFF999999).map { it.toInt() }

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
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) { Screen() }
        }
        current = WeakReference(this)
        refresh()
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

    @Composable
    private fun Screen() {
        val rev = revision
        val p = prefs
        val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
        Scaffold(
            modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
            topBar = {
                LargeTopAppBar(title = { Text("DCRefresher Mobile") }, scrollBehavior = scroll)
            },
        ) { padding ->
            LazyColumn(
                Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()).imePadding(),
                contentPadding = PaddingValues(bottom = padding.calculateBottomPadding() + 8.dp),
            ) {
                if (p != null) {
                    for (group in patchGroups) {
                        stickyHeader(key = group.title) { SectionHeader(group) }
                        itemsIndexed(group.patches, key = { _, it -> it.key }) { i, patch ->
                            PatchRow(p, patch, rev, divider = i < group.patches.lastIndex)
                        }
                    }
                }
                item { Footer() }
            }
        }
        dialog?.let { d ->
            AlertDialog(
                onDismissRequest = { dialog = null },
                text = { Text(d.message) },
                confirmButton = {
                    TextButton(onClick = { dialog = null; d.onConfirm() }) { Text(d.confirm ?: "확인") }
                },
                dismissButton = { if (d.confirm != null) TextButton(onClick = { dialog = null }) { Text("취소") } },
            )
        }
    }

    // 스크롤 중에는 목록 위에 고정되므로 배경을 직접 칠한다.
    @Composable
    private fun SectionHeader(group: PatchGroup) {
        val p = prefs ?: return
        val on = run {
            edits
            group.patches.count { p.getBoolean(it.key, it.default) }
        }
        Row(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(group.title, Modifier.weight(1f), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
            Text("${on}/${group.patches.size}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
        }
    }

    // 목록 항목은 겹쳐 그려지므로 행과 옵션 패널은 세로로 묶어야 한다.
    @Composable
    private fun PatchRow(p: SharedPreferences, patch: Patch, rev: Int, divider: Boolean) {
        val on = run { edits; p.getBoolean(patch.key, patch.default) }
        Column {
            SwitchRow(
                title = patch.title,
                summary = patch.summary.ifEmpty { null },
                checked = on,
                onChange = {
                    p.edit { putBoolean(patch.key, it) }
                    edits++
                },
            )
            AnimatedVisibility(on && patch.options.isNotEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                        .clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(vertical = 4.dp),
                ) {
                    for (opt in patch.options) when (val def = opt.default) {
                        is Boolean -> SwitchRow(
                            title = opt.title,
                            checked = run { edits; p.getBoolean(opt.key, def) },
                            onChange = {
                                p.edit { putBoolean(opt.key, it) }
                                edits++
                            },
                        )
                        is String -> {
                            var text by remember(opt.key, rev) { mutableStateOf(pendingText[opt.key] ?: p.getString(opt.key, def).orEmpty()) }
                            Text(
                                opt.title,
                                Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 6.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelMedium,
                            )
                            OutlinedTextField(
                                value = text,
                                onValueChange = {
                                    text = it
                                    pendingText[opt.key] = it
                                },
                                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp).fillMaxWidth(),
                            )
                        }
                        is Int -> {
                            Text(
                                opt.title,
                                Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 6.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelMedium,
                            )
                            ColorDots(p, opt.key, def)
                        }
                    }
                }
            }
            if (divider) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
        }
    }

    @Composable
    private fun ColorDots(p: SharedPreferences, key: String, def: Int) {
        val value = run { edits; p.getInt(key, def) }
        FlowRow(
            Modifier.padding(start = 8.dp, end = 8.dp, bottom = 4.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (c in COLOR_PRESETS) {
                val selected = c == value
                Box(
                    Modifier.padding(4.dp).size(32.dp).clip(CircleShape).background(Color(c))
                        .border(2.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                        .selectable(selected = selected, role = Role.RadioButton) {
                            p.edit { putInt(key, c) }
                            edits++
                        },
                )
            }
        }
    }

    @Composable
    private fun Footer() {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$TARGET_PACKAGE".toUri())) },
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Default.Info, null, Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text("앱 정보")
            }
            OutlinedButton(
                onClick = {
                    val p = prefs ?: return@OutlinedButton
                    dialog = Dialog("$TARGET_NAME 설정을 초기화할까요?", "초기화") {
                        pendingText.clear()
                        // clear() 대신 키별 remove: 원격 리스너 알림 보장.
                        p.edit { p.all.keys.forEach { remove(it) } }
                        revision++
                    }
                },
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Default.Refresh, null, Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text("초기화")
            }
        }
    }

    // 행 전체가 스위치 역할을 한다. 스위치 자체는 입력을 받지 않아 두 번 토글되지 않는다.
    @Composable
    private fun SwitchRow(title: String, summary: String? = null, checked: Boolean, onChange: (Boolean) -> Unit) {
        ListItem(
            headlineContent = { Text(title) },
            supportingContent = { summary?.let { Text(it) } },
            trailingContent = { Switch(checked = checked, onCheckedChange = null) },
            // 기본 컨테이너 색은 불투명하므로 옵션 패널 색이 비치도록 투명하게 둔다.
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        )
    }
}
