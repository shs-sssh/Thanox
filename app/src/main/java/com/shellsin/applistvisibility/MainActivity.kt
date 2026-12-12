package com.shellsin.applistvisibility

import android.content.pm.ApplicationInfo
import android.os.Looper
import android.os.Handler
import android.content.ContentObserver
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.onDispose
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class InstalledApp(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val uid: Int,
    val userId: Int = uid / 100_000
) {
    val key: String get() = "$userId:$packageName"
}
private enum class Page(val title: String) {
    APPS("应用规则"), TEMPLATES("模板"), LOGS("日志"), SETTINGS("设置")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { ThanoxHome() } }
    }
}

@Composable
internal fun VisibilityScreen(onBack: (() -> Unit)? = null) {
    val context = LocalContext.current
    var config by remember { mutableStateOf(ConfigStore.load(context)) }
    var page by remember { mutableStateOf(Page.APPS) }
    val apps = remember { mutableStateListOf<InstalledApp>() }
    var search by remember { mutableStateOf("") }
    var appFilter by remember { mutableStateOf(AppListFilter.THIRD_PARTY) }
    var showIsolationWarning by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<InstalledApp?>(null) }
    var message by remember { mutableStateOf("") }
    var templateName by remember { mutableStateOf("") }
    var selectedTemplate by remember { mutableStateOf<String?>(null) }
    var logs by remember { mutableStateOf(ConfigStore.readLogs(context)) }

    BackHandler(enabled = selectedTemplate != null || selected != null) {
        if (selected != null) selected = null else selectedTemplate = null
    }

    fun save(next: VisibilityConfig) {
        runCatching {
            ConfigStore.save(context, next)
            config = next
            message = "配置已保存并同步到 system_server"
        }.onFailure { message = "保存失败：${it.message}" }
    }

    var snapshotStatus by remember { mutableStateOf(InstalledAppsSnapshotStatus()) }
    val scope = rememberCoroutineScope()
    suspend fun refreshInstalledApps() {
        runCatching {
            withContext(Dispatchers.IO) {
                val snapshot = ConfigStore.installedApps(context)
                val status = ConfigStore.installedAppsStatus(context)
                val installed = if (snapshot.isNotEmpty()) {
                    snapshot.map { InstalledApp(it.packageName, it.label, it.system, it.uid, it.userId) }
                } else {
                    @Suppress("DEPRECATION")
                    context.packageManager.getInstalledApplications(PackageManager.GET_META_DATA).map {
                        InstalledApp(
                            it.packageName,
                            runCatching { it.loadLabel(context.packageManager).toString() }.getOrDefault(it.packageName),
                            (it.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0,
                            it.uid
                        )
                    }
                }
                Triple(installed, status, snapshot.isEmpty())
            }
        }.onSuccess { (installed, status, usedFallback) ->
            apps.clear()
            apps.addAll(installed.distinctBy { it.key }.sortedWith(compareBy({ it.userId }, { it.label.lowercase() })))
            snapshotStatus = status
            if (usedFallback) {
                message = "多用户应用快照暂不可用，当前先显示本空间应用；system_server 更新快照后页面会自动刷新。"
            } else if (message.startsWith("多用户应用快照")) {
                message = ""
            }
        }.onFailure { message = "读取应用列表失败：${it.message}" }
    }

    LaunchedEffect(context) { refreshInstalledApps() }
    DisposableEffect(context, scope) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                scope.launch { refreshInstalledApps() }
            }
        }
        context.contentResolver.registerContentObserver(ConfigStore.CONFIG_URI, true, observer)
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) TextButton(onClick = onBack) { Text("返回") }
                Text("隐藏应用列表", style = MaterialTheme.typography.headlineSmall)
            }
            Text(if (ConfigStore.isHookActive(context)) "system_server Hook：运行中（心跳正常）" else "system_server Hook：未运行或状态已过期")
            Text(ConfigStore.hookStatusMessage(context), style = MaterialTheme.typography.bodySmall)
            Text(
                when {
                    snapshotStatus.userIds.isEmpty() -> "用户空间枚举：尚未获得 system_server 快照"
                    snapshotStatus.failedUserIds.isEmpty() -> "已枚举用户空间：${snapshotStatus.userIds.joinToString()}"
                    else -> "已枚举用户空间：${snapshotStatus.userIds.joinToString()} · 读取失败：${snapshotStatus.failedUserIds.joinToString()}"
                },
                style = MaterialTheme.typography.bodySmall
            )
            Text("应用快照：${apps.size} 个应用 · 累计过滤：${ConfigStore.filterCount(context)} 次", style = MaterialTheme.typography.bodySmall)

            TabRow(selectedTabIndex = page.ordinal) {
                Page.entries.forEach { item ->
                    Tab(selected = page == item, onClick = { page = item }, text = { Text(item.title) })
                }
            }

            when (page) {
                Page.APPS -> {
                    OutlinedTextField(
                        value = search, onValueChange = { search = it },
                        modifier = Modifier.fillMaxWidth(), label = { Text("搜索名称或包名") },
                        singleLine = true
                    )
                    Text(
                        "配置顺序：先到“模板”页新建模板并设置白名单/黑名单及应用集合；再点这里的应用，选择要绑定的模板，保存后由 system_server 按调用应用和用户空间执行过滤。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    AppTypeTabs(

                        selected = appFilter,

                        thirdPartyCount = apps.count { !it.isSystem },

                        systemCount = apps.count { it.isSystem },

                        allCount = apps.size,

                        onSelected = { appFilter = it }

                    )
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(apps.filter {
                            (when (appFilter) {
                                AppListFilter.THIRD_PARTY -> !it.isSystem
                                AppListFilter.SYSTEM -> it.isSystem
                                AppListFilter.ALL -> true
                            }) && (it.label.contains(search, true) || it.packageName.contains(search, true))
                        }, key = { it.key }) { app ->
                            val rule = config.scope[app.key] ?: config.scope[app.packageName]
                            Card(
                                modifier = Modifier.fillMaxWidth().clickable { selected = app }
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(app.label, style = MaterialTheme.typography.titleMedium)
                                        Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                                        Text("用户空间：${app.userId}", style = MaterialTheme.typography.labelSmall)
                                    }
                                    Text(when {
                                        rule == null -> "未配置"
                                        rule.useWhitelist -> "白名单"
                                        else -> "黑名单"
                                    })
                                }
                            }
                        }
                    }
                }
                Page.TEMPLATES -> {
                    val editingName = selectedTemplate
                    if (editingName == null) {
                        OutlinedTextField(
                            value = templateName, onValueChange = { templateName = it },
                            modifier = Modifier.fillMaxWidth(), label = { Text("模板名称") },
                            singleLine = true
                        )
                        Text(
                            "先输入模板名称，再点新建。创建后会直接进入模板编辑：勾选要隐藏或允许的应用，返回后即可在应用规则中绑定该模板。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(onClick = {
                            val name = templateName.trim()
                            when {
                                name.isEmpty() -> message = "请先填写模板名称"
                                name in config.templates -> message = "模板名称已存在，请换一个名称"
                                else -> {
                                    val next = config.copy(templates = config.templates + (name to VisibilityTemplate()))
                                    save(next)
                                    templateName = ""
                                    search = ""
                                    selectedTemplate = name
                                    message = "模板已创建，请在下方选择应用并设置白名单/黑名单"
                                }
                            }
                        }) { Text("新建并配置模板") }
                        LazyColumn {
                            items(config.templates.keys.toList()) { name ->
                                val template = config.templates[name] ?: VisibilityTemplate()
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(name)
                                        Text("${template.appList.size} 个应用 · ${if (template.isWhitelist) "白名单" else "黑名单"}", style = MaterialTheme.typography.bodySmall)
                                    }
                                    TextButton(onClick = { selectedTemplate = name }) { Text("编辑") }
                                    TextButton(onClick = {
                                        save(config.copy(templates = config.templates - name))
                                    }) { Text("删除") }
                                }
                            }
                        }
                    } else {
                        val template = config.templates[editingName]
                        if (template == null) {
                            Text("模板不存在")
                            TextButton(onClick = { selectedTemplate = null }) { Text("返回模板列表") }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { selectedTemplate = null }) { Text("返回模板") }
                                Text(editingName, style = MaterialTheme.typography.titleMedium)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("模板作为白名单", modifier = Modifier.weight(1f))
                                Switch(
                                    checked = template.isWhitelist,
                                    onCheckedChange = { enabled ->
                                        save(config.copy(templates = config.templates + (editingName to template.copy(isWhitelist = enabled))))
                                    }
                                )
                            }
                            Text(
                                if (template.isWhitelist) {
                                    "白名单模式：只有勾选的应用对调用方可见，未勾选的应用会被隐藏。"
                                } else {
                                    "黑名单模式：勾选的应用对调用方隐藏，未勾选的应用保持可见。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedTextField(
                                value = search, onValueChange = { search = it },
                                modifier = Modifier.fillMaxWidth(), label = { Text("搜索应用名称或包名") },
                                singleLine = true
                            )
                            AppTypeTabs(

                                selected = appFilter,

                                thirdPartyCount = apps.count { !it.isSystem },

                                systemCount = apps.count { it.isSystem },

                                allCount = apps.size,

                                onSelected = { appFilter = it }

                            )
                            val visibleApps = apps.filter {
                                (when (appFilter) {
                                    AppListFilter.THIRD_PARTY -> !it.isSystem
                                    AppListFilter.SYSTEM -> it.isSystem
                                    AppListFilter.ALL -> true
                                }) && (it.label.contains(search, true) || it.packageName.contains(search, true))
                            }
                            Text("已选 ${template.appList.size} 个应用", style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = {
                                    save(config.copy(templates = config.templates + (
                                        editingName to template.copy(appList = template.appList + visibleApps.map { it.key })
                                    )))
                                }) { Text("全选当前筛选") }
                                TextButton(onClick = {
                                    save(config.copy(templates = config.templates + (
                                        editingName to template.copy(appList = template.appList - visibleApps.map { it.key }.toSet())
                                    )))
                                }) { Text("清空当前筛选") }
                            }
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                items(visibleApps, key = { it.key }) { app ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(app.label)
                                            Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                                            Text("用户空间：${app.userId}", style = MaterialTheme.typography.labelSmall)
                                        }
                                        Checkbox(
                                            checked = app.key in template.appList,
                                            onCheckedChange = { checked ->
                                                val packages = if (checked) template.appList + app.key else template.appList - app.key
                                                save(config.copy(templates = config.templates + (editingName to template.copy(appList = packages))))
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Page.LOGS -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { logs = ConfigStore.readLogs(context) }) { Text("刷新") }
                        TextButton(onClick = {
                            ConfigStore.clearLogs(context)
                            logs = ""
                        }) { Text("清空") }
                    }
                    LazyColumn {
                        items(logs.lines().filter { it.isNotBlank() }.asReversed()) { line ->
                            Text(line, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Page.SETTINGS -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("详细过滤日志")
                            Text("记录每次命中", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = config.detailLog, onCheckedChange = {
                            save(config.copy(detailLog = it))
                        })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("强制启用 App Data Isolation")
                            Text("兼容性变更 143937733", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = config.forceMountData, onCheckedChange = { enabled ->
                            if (enabled) showIsolationWarning = true
                            else save(config.copy(forceMountData = false))
                        })
                    }
                    Text(
                        "强制启用 App Data Isolation 会覆盖 Android 兼容性变更 143937733 的原始判断，可能影响系统或应用兼容性。默认关闭。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    Text("日志上限：${config.maxLogSize} KB")
                    Text("配置保存在设备保护存储中。")
                }
            }
            if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
        }
    }

    if (showIsolationWarning) {
        AlertDialog(
            onDismissRequest = { showIsolationWarning = false },
            title = { Text("高风险兼容性设置") },
            text = {
                Text(
                    "强制启用 App Data Isolation 会覆盖 Android 对兼容性变更 143937733 的原始判断。部分系统版本或应用可能因此无法正常访问数据。默认应保持关闭；只有确认设备和目标应用需要时才启用。"
                )
            },
            confirmButton = {
                Button(onClick = {
                    save(config.copy(forceMountData = true))
                    showIsolationWarning = false
                }) { Text("仍然启用") }
            },
            dismissButton = {
                TextButton(onClick = { showIsolationWarning = false }) { Text("保持关闭") }
            }
        )
    }

    selected?.let { app ->
        val old = config.scope[app.key] ?: config.scope[app.packageName] ?: AppRule()
        var whitelist by remember(app.key) { mutableStateOf(old.useWhitelist) }
        var excludeSystem by remember(app.packageName) { mutableStateOf(old.excludeSystemApps) }
        var extra by remember(app.packageName) { mutableStateOf(old.extraAppList.joinToString("\n")) }
        var templates by remember(app.packageName) { mutableStateOf(old.applyTemplates) }

        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(app.label) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                    Text("用户空间：${app.userId}", style = MaterialTheme.typography.labelSmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("白名单模式", modifier = Modifier.weight(1f))
                        Switch(checked = whitelist, onCheckedChange = { whitelist = it })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("白名单排除系统应用", modifier = Modifier.weight(1f))
                        Switch(checked = excludeSystem, onCheckedChange = { excludeSystem = it })
                    }
                    Text("额外应用：每行一个包名；默认按当前用户空间匹配，也可写成 userId:packageName")
                    OutlinedTextField(value = extra, onValueChange = { extra = it }, minLines = 3)
                    config.templates.keys.forEach { name ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = name in templates,
                                onCheckedChange = { enabled ->
                                    templates = if (enabled) templates + name else templates - name
                                }
                            )
                            Text(name)
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val rule = AppRule(
                        useWhitelist = whitelist,
                        excludeSystemApps = excludeSystem,
                        applyTemplates = templates,
                        extraAppList = extra.lines().map { it.trim() }.filter { it.isNotEmpty() }
                            .map { if (':' in it) it else "${app.userId}:$it" }.toSet()
                    )
                    save(config.copy(scope = config.scope + (app.key to rule)))
                    selected = null
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = {
                    save(config.copy(scope = config.scope - app.key))
                    selected = null
                }) { Text("移除规则") }
            }
        )
    }
}
