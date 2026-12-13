package com.shellsin.applistvisibility

import android.content.pm.ApplicationInfo
import android.os.Looper
import android.os.Handler
import android.database.ContentObserver
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
@Composable
private fun UserSpaceSelector(
    selectedUserId: Int,
    availableUserIds: List<Int>,
    userLabel: (Int) -> String,
    onSelected: (Int) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("用户空间", style = MaterialTheme.typography.bodyMedium)
        Box {
            TextButton(onClick = { expanded = true }) {
                Text("${userLabel(selectedUserId)} · ID $selectedUserId")
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                availableUserIds.forEach { userId ->
                    DropdownMenuItem(
                        text = { Text("${userLabel(userId)} · ID $userId") },
                        onClick = { onSelected(userId); expanded = false }
                    )
                }
            }
        }
    }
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
    var resolverScopeRequesting by remember { mutableStateOf(false) }
    var resolverScopeMessage by remember { mutableStateOf("") }
    var batchSelectingCallers by remember { mutableStateOf(false) }
    var selectedCallerApps by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showBatchTemplateDialog by remember { mutableStateOf(false) }
    var batchWhitelist by remember { mutableStateOf(false) }
    var batchTemplates by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedCallerUserId by remember { mutableStateOf(0) }
    var selectedTemplateUserId by remember { mutableStateOf(0) }
    var message by remember { mutableStateOf("") }
    var templateName by remember { mutableStateOf("") }
    var selectedTemplate by remember { mutableStateOf<String?>(null) }
    var logs by remember { mutableStateOf(ConfigStore.readLogs(context)) }

    BackHandler(
        enabled = selectedTemplate != null || selected != null || showBatchTemplateDialog || batchSelectingCallers
    ) {
        when {
            showBatchTemplateDialog -> showBatchTemplateDialog = false
            selected != null -> selected = null
            selectedTemplate != null -> selectedTemplate = null
            batchSelectingCallers -> {
                batchSelectingCallers = false
                selectedCallerApps = emptySet()
            }
        }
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
    val availableUserIds = (snapshotStatus.userIds + apps.map { it.userId }).distinct().sorted().ifEmpty { listOf(0) }
    fun userSpaceLabel(userId: Int): String =
        snapshotStatus.userLabels[userId] ?: if (userId == 0) "主空间" else "用户 $userId"
    fun requestResolverScopes() {
        if (resolverScopeRequesting) return
        val targets = buildList {
            add("android")
            @Suppress("DEPRECATION")
            if (runCatching {
                    context.packageManager.getPackageInfo("com.android.intentresolver", 0)
                }.isSuccess
            ) add("com.android.intentresolver")
        }
        resolverScopeRequesting = true
        resolverScopeMessage = "正在请求 LSPosed 系统分享面板作用域…"
        val results = linkedMapOf<String, String>()
        targets.forEach { target ->
            ThanoxRemoteConfig.requestScope(target) { approved, result ->
                Handler(Looper.getMainLooper()).post {
                    results[target] = if (approved) "已授权" else "未授权：$result"
                    if (results.size == targets.size) {
                        resolverScopeRequesting = false
                        resolverScopeMessage = results.entries.joinToString("；") { (pkg, status) ->
                            "$pkg：$status"
                        } + "。新作用域需要重新加载对应进程后才生效。"
                    }
                }
            }
        }
    }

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
    LaunchedEffect(availableUserIds) {
        if (selectedCallerUserId !in availableUserIds) selectedCallerUserId = availableUserIds.firstOrNull() ?: 0
        if (selectedTemplateUserId !in availableUserIds) selectedTemplateUserId = availableUserIds.firstOrNull() ?: 0
    }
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
            if (!ConfigStore.isHookActive(context)) {
                Text("system_server Hook：尚未确认初始化成功", style = MaterialTheme.typography.bodySmall)
            }
            Text(
                when {
                    snapshotStatus.userIds.isEmpty() -> "用户空间枚举：尚未获得 system_server 快照"
                    snapshotStatus.failedUserIds.isEmpty() -> "已枚举用户空间：${snapshotStatus.userIds.joinToString()}"
                    else -> "已枚举用户空间：${snapshotStatus.userIds.joinToString()} · 读取失败：${snapshotStatus.failedUserIds.joinToString()}"
                },
                style = MaterialTheme.typography.bodySmall
            )
            Text("应用快照：${apps.size} 个应用 · 累计过滤：${ConfigStore.filterCount(context)} 次", style = MaterialTheme.typography.bodySmall)
            if (page == Page.APPS) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("分享面板隐藏", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "需要 Android / Intent Resolver 作用域；安装新版本后还需重新加载系统进程。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(
                        onClick = ::requestResolverScopes,
                        enabled = !resolverScopeRequesting
                    ) { Text(if (resolverScopeRequesting) "请求中" else "授权系统作用域") }
                }
                if (resolverScopeMessage.isNotBlank()) {
                    Text(
                        resolverScopeMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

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
                    UserSpaceSelector(
                        selectedUserId = selectedCallerUserId,
                        availableUserIds = availableUserIds,
                        userLabel = ::userSpaceLabel,
                        onSelected = { selectedCallerUserId = it }
                    )
                    val callerApps = apps.filter { it.userId == selectedCallerUserId }
                    val visibleCallerApps = callerApps.filter { app ->
                        (when (appFilter) {
                            AppListFilter.THIRD_PARTY -> !app.isSystem
                            AppListFilter.SYSTEM -> app.isSystem
                            AppListFilter.ALL -> true
                        }) && (app.label.contains(search, true) || app.packageName.contains(search, true))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (batchSelectingCallers) "已选择 ${selectedCallerApps.size} 个调用应用" else "应用规则",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall
                        )
                        TextButton(onClick = {
                            batchSelectingCallers = !batchSelectingCallers
                            selectedCallerApps = emptySet()
                        }) {
                            Text(if (batchSelectingCallers) "退出批量" else "批量选择")
                        }
                    }
                    if (batchSelectingCallers) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = {
                                selectedCallerApps = selectedCallerApps + visibleCallerApps.map { it.key }
                            }) { Text("全选当前筛选") }
                            TextButton(onClick = {
                                selectedCallerApps = selectedCallerApps - visibleCallerApps.map { it.key }.toSet()
                            }) { Text("取消当前筛选") }
                            Button(
                                enabled = selectedCallerApps.isNotEmpty(),
                                onClick = {
                                    batchWhitelist = false
                                    batchTemplates = emptySet()
                                    showBatchTemplateDialog = true
                                }
                            ) { Text("批量设置") }
                        }
                    }
                    AppTypeTabs(

                        selected = appFilter,

                        thirdPartyCount = callerApps.count { !it.isSystem },

                        systemCount = callerApps.count { it.isSystem },

                        allCount = callerApps.size,

                        onSelected = { appFilter = it }

                    )
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(visibleCallerApps, key = { it.key }) { app ->
                            val rule = config.scope[app.key] ?: config.scope[app.packageName]
                            Card(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    if (batchSelectingCallers) {
                                        selectedCallerApps = if (app.key in selectedCallerApps) {
                                            selectedCallerApps - app.key
                                        } else {
                                            selectedCallerApps + app.key
                                        }
                                    } else {
                                        selected = app
                                    }
                                }
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (batchSelectingCallers) {
                                        Checkbox(
                                            checked = app.key in selectedCallerApps,
                                            onCheckedChange = { checked ->
                                                selectedCallerApps = if (checked) selectedCallerApps + app.key
                                                    else selectedCallerApps - app.key
                                            }
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(app.label, style = MaterialTheme.typography.titleMedium)
                                        Text(app.packageName, style = MaterialTheme.typography.bodySmall)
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
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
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
                            UserSpaceSelector(
                                selectedUserId = selectedTemplateUserId,
                                availableUserIds = availableUserIds,
                                userLabel = ::userSpaceLabel,
                                onSelected = { selectedTemplateUserId = it }
                            )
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

                                thirdPartyCount = apps.count { it.userId == selectedTemplateUserId && !it.isSystem },

                                systemCount = apps.count { it.userId == selectedTemplateUserId && it.isSystem },

                                allCount = apps.count { it.userId == selectedTemplateUserId },

                                onSelected = { appFilter = it }

                            )
                            val visibleApps = apps.filter { it.userId == selectedTemplateUserId }.filter {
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
                            LazyColumn(
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(1.dp)
                            ) {
                                items(visibleApps, key = { it.key }) { app ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 1.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(app.label, maxLines = 1)
                                            Text(
                                                app.packageName,
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 1
                                            )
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

    if (showBatchTemplateDialog) {
        val availableTemplates = config.templates.filterValues { it.isWhitelist == batchWhitelist }.keys
        AlertDialog(
            onDismissRequest = { showBatchTemplateDialog = false },
            title = { Text("批量设置 ${selectedCallerApps.size} 个应用") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("白名单模式", modifier = Modifier.weight(1f))
                        Switch(
                            checked = batchWhitelist,
                            onCheckedChange = {
                                batchWhitelist = it
                                batchTemplates = emptySet()
                            }
                        )
                    }
                    Text(
                        if (batchWhitelist) "只显示勾选模板中的应用" else "隐藏勾选模板中的应用",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (availableTemplates.isEmpty()) {
                        Text("没有符合当前模式的模板，请先到“模板”页创建。")
                    } else {
                        availableTemplates.forEach { name ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = name in batchTemplates,
                                    onCheckedChange = { checked ->
                                        batchTemplates = if (checked) batchTemplates + name
                                            else batchTemplates - name
                                    }
                                )
                                Text(name)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val selectedTemplates = batchTemplates.intersect(availableTemplates)
                    val nextScope = config.scope.toMutableMap()
                    selectedCallerApps.forEach { key ->
                        val app = apps.firstOrNull { it.key == key } ?: return@forEach
                        val old = config.scope[key] ?: config.scope[app.packageName] ?: AppRule()
                        val sameMode = old.useWhitelist == batchWhitelist
                        nextScope[key] = old.copy(
                            useWhitelist = batchWhitelist,
                            excludeSystemApps = batchWhitelist && old.excludeSystemApps,
                            applyTemplates = selectedTemplates,
                            extraAppList = if (sameMode) old.extraAppList else old.extraOppositeAppList,
                            extraOppositeAppList = if (sameMode) old.extraOppositeAppList else old.extraAppList
                        )
                    }
                    save(config.copy(scope = nextScope))
                    showBatchTemplateDialog = false
                    batchSelectingCallers = false
                    selectedCallerApps = emptySet()
                }) { Text("应用到所选应用") }
            },
            dismissButton = {
                TextButton(onClick = { showBatchTemplateDialog = false }) { Text("取消") }
            }
        )
    }

    selected?.let { app ->
        val old = config.scope[app.key] ?: config.scope[app.packageName] ?: AppRule()
        var whitelist by remember(app.key) { mutableStateOf(old.useWhitelist) }
        var excludeSystem by remember(app.key) { mutableStateOf(old.excludeSystemApps) }
        var extra by remember(app.key) { mutableStateOf(old.extraAppList.map { it.removePrefix("${app.userId}:") }.joinToString("\n")) }
        var extraOpposite by remember(app.key) { mutableStateOf(old.extraOppositeAppList.map { it.removePrefix("${app.userId}:") }.joinToString("\n")) }
        var templates by remember(app.key) { mutableStateOf(old.applyTemplates) }

        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(app.label) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                    Text("用户空间：${app.userId}", style = MaterialTheme.typography.labelSmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("白名单模式", modifier = Modifier.weight(1f))
                        Switch(checked = whitelist, onCheckedChange = { enabled ->
                            if (enabled != whitelist) {
                                val previousExtra = extra
                                extra = extraOpposite
                                extraOpposite = previousExtra
                                templates = emptySet()
                            }
                            whitelist = enabled
                        })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("白名单排除系统应用", modifier = Modifier.weight(1f))
                        Switch(checked = excludeSystem, enabled = whitelist, onCheckedChange = { excludeSystem = it })
                    }
                    Text(if (whitelist) "额外可见应用：每行一个包名；默认属于当前空间，也可填写 userId:packageName" else "额外隐藏应用：每行一个包名；默认属于当前空间，也可填写 userId:packageName")
                    OutlinedTextField(value = extra, onValueChange = { extra = it }, minLines = 2)
                    Text(if (whitelist) "反向例外：额外隐藏的应用" else "反向例外：额外可见的应用")
                    OutlinedTextField(value = extraOpposite, onValueChange = { extraOpposite = it }, minLines = 2)
                    config.templates.filterValues { it.isWhitelist == whitelist }.keys.forEach { name ->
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
                            .map { if (':' in it) it else "${app.userId}:$it" }.toSet(),
                        extraOppositeAppList = extraOpposite.lines().map { it.trim() }.filter { it.isNotEmpty() }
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
