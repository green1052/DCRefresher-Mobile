package com.green1052.dcinside

import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.lang.ref.WeakReference

class SettingsActivity : ComponentActivity() {
    private var query by mutableStateOf("")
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
        private val OK_COLOR = Color(0xFF30A46C)
        private val ERROR_COLOR = Color(0xFFE5484D)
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
        savedInstanceState?.let { query = it.getString(STATE_QUERY).orEmpty() }
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) { Screen() }
        }
        current = WeakReference(this)
        refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_QUERY, query)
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
        val q = query.trim()
        val searching = q.isNotEmpty()
        val groups = remember(q) {
            patchGroups.mapNotNull { g ->
                val patches = g.patches.filter {
                    q.isEmpty() || it.title.contains(q, true) || it.summary.contains(q, true) ||
                        it.options.any { o -> o.title.contains(q, true) }
                }
                if (patches.isEmpty()) null else g to patches
            }
        }
        val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
        val list = rememberLazyListState()
        // 검색할 때 목록이 아래로 내려가 있으면 결과를 놓친다. 결과 첫머리로 올린다.
        LaunchedEffect(q) { if (searching && list.firstVisibleItemIndex > 0) list.scrollToItem(0) }
        Scaffold(
            modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
            topBar = {
                Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
                    // 접힌 뒤의 톤 색이면 바로 아래 검색창 영역(surface)과 경계선이 보인다.
                    LargeTopAppBar(
                        title = { Text("DCRefresher Mobile") },
                        scrollBehavior = scroll,
                        colors = TopAppBarDefaults.largeTopAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            scrolledContainerColor = MaterialTheme.colorScheme.surface,
                        ),
                    )
                    SearchField()
                }
            },
        ) { padding ->
            LazyColumn(
                Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()).imePadding(),
                state = list,
                contentPadding = PaddingValues(bottom = padding.calculateBottomPadding() + 8.dp),
            ) {
                if (!searching) item { AppCard(rev) }
                if (p != null) {
                    if (groups.isEmpty()) item { Note("'$q' 검색 결과 없음") }
                    for ((group, patches) in groups) {
                        stickyHeader(key = group.title) { SectionHeader(group) }
                        itemsIndexed(patches, key = { _, it -> it.key }) { i, patch ->
                            PatchRow(p, patch, rev, divider = i < patches.lastIndex)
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

    @Composable
    private fun AppCard(rev: Int) {
        val s = service ?: return
        val pkg = remember(rev) { runCatching { packageManager.getPackageInfo(TARGET_PACKAGE, 0) }.getOrNull() }
        val inScope = remember(rev) { runCatching { TARGET_PACKAGE in s.scope }.getOrDefault(false) }
        val running = remember(rev) { runCatching { s.runningTargets.any { it.processName == TARGET_PACKAGE } }.getOrDefault(false) }
        val bitmap = remember(rev) { icon() }
        Card(
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            ListItem(
                headlineContent = { Text(TARGET_NAME) },
                supportingContent = {
                    Text(
                        listOfNotNull(
                            pkg?.versionName?.let { "v$it" } ?: "미설치",
                            if (inScope) "범위 포함" else "범위 제외",
                            "실행 중".takeIf { running },
                        ).joinToString(", ") + "\n설정 변경 시 앱이 자동 종료됩니다."
                    )
                },
                leadingContent = { bitmap?.let { Image(it, null, Modifier.size(44.dp)) } },
                trailingContent = { Dot(if (inScope) OK_COLOR else ERROR_COLOR) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
            if (!inScope && pkg != null) Button(
                onClick = {
                    s.requestScope(listOf(TARGET_PACKAGE), object : XposedService.OnScopeEventListener {
                        override fun onScopeRequestApproved(approved: List<String>) = onVisible { it.refresh() }
                        override fun onScopeRequestFailed(message: String) = onVisible { it.dialog = Dialog("범위 추가 실패: $message") }
                    })
                },
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            ) { Text("범위에 추가") }
        }
    }

    // M3 검색 바 모양: 밑줄 없는 색조 표면 알약. 앱 바 아래 고정이라 스크롤해도 보인다.
    @Composable
    private fun SearchField() {
        TextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp).fillMaxWidth(),
            placeholder = { Text("기능 검색") },
            singleLine = true,
            shape = CircleShape,
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "지우기") }
            },
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
        )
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
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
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
            Text(
                "디시인사이드 개선 모듈",
                Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }

    @Composable
    private fun Note(text: String) {
        Text(
            text,
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 48.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
    }

    @Composable
    private fun Dot(color: Color) {
        Box(Modifier.padding(3.dp).size(10.dp).clip(CircleShape).background(color))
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
