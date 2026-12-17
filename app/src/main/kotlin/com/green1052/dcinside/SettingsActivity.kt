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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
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
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) { Screen() }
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
        val q = query.trim()
        val groups = remember(q) {
            patchGroups.mapNotNull { g ->
                val patches = g.patches.filter {
                    q.isEmpty() || it.title.contains(q, true) || it.summary.contains(q, true) ||
                        it.options.any { o -> o.title.contains(q, true) }
                }
                if (patches.isEmpty()) null else g to patches
            }
        }
        Scaffold(
            topBar = {
                TopAppBar(title = {
                    Column {
                        Text("DCRefresher Mobile")
                        Text("디시인사이드 개선 모듈", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                })
            },
        ) { padding ->
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp),
            ) {
                item { Status(rev) }
                item { AppCard(rev) }
                item { SearchField() }
                if (p == null) {
                    item { Note("프레임워크 미연결. 모듈을 활성화하세요.") }
                } else {
                    if (groups.isEmpty()) item { Note("'$q' 검색 결과 없음") }
                    items(groups, key = { it.first.title }) { (group, patches) -> GroupCard(p, group, patches, rev) }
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
    private fun Status(rev: Int) {
        val info = remember(rev) {
            service?.let { runCatching { "${it.frameworkName} ${it.frameworkVersion}, API ${it.apiVersion}" }.getOrNull() }
        }
        OutlinedCard(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            ListItem(
                headlineContent = { Text(if (info != null) "프레임워크 연결됨" else "프레임워크 미연결") },
                supportingContent = { Text(info ?: "모듈을 활성화하세요.") },
                leadingContent = { Dot(if (info != null) OK_COLOR else ERROR_COLOR) },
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
        OutlinedCard(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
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

    @Composable
    private fun SearchField() {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp).fillMaxWidth(),
            placeholder = { Text("기능 검색") },
            singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, null) },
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
        val arrow by animateFloatAsState(if (open) 180f else 0f, label = "arrow")
        OutlinedCard(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            ListItem(
                headlineContent = { Text(group.title) },
                supportingContent = { Text("$on/${group.patches.size}") },
                modifier = Modifier.clickable(onClickLabel = if (open) "접기" else "펼치기") {
                    if (!expanded.remove(id)) expanded += id
                },
                trailingContent = { Icon(Icons.Default.ArrowDropDown, null, Modifier.rotate(arrow)) },
            )
            AnimatedVisibility(open) {
                Column { patches.forEach { PatchRow(p, it, rev) } }
            }
        }
    }

    @Composable
    private fun PatchRow(p: SharedPreferences, patch: Patch, rev: Int) {
        val on = run { edits; p.getBoolean(patch.key, patch.default) }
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
                Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 10.dp)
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
                }
            }
        }
    }

    @Composable
    private fun Footer() {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(
                onClick = { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$TARGET_PACKAGE".toUri())) },
                modifier = Modifier.weight(1f),
            ) { Text("앱 정보") }
            TextButton(
                onClick = {
                    val p = prefs ?: return@TextButton
                    dialog = Dialog("$TARGET_NAME 설정을 초기화할까요?", "초기화") {
                        pendingText.clear()
                        // clear() 대신 키별 remove: 원격 리스너 알림 보장.
                        p.edit { p.all.keys.forEach { remove(it) } }
                        revision++
                    }
                },
                modifier = Modifier.weight(1f),
            ) { Text("초기화") }
        }
    }

    @Composable
    private fun Note(text: String) {
        Text(
            text,
            Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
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
