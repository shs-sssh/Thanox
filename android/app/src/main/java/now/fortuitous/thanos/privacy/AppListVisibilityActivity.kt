package now.fortuitous.thanos.privacy

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import github.tornaco.android.thanos.core.app.ThanosManager

class AppListVisibilityActivity : ComponentActivity() {
    companion object {
        fun start(context: Context) {
            context.startActivity(Intent(context, AppListVisibilityActivity::class.java))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                AppListVisibilityScreen(
                    context = this,
                    onBack = { finish() }
                )
            }
        }
    }
}

private data class VisibilityApp(
    val packageName: String,
    val label: String,
    val isSystem: Boolean
)

private enum class VisibilityPage(val title: String) {
    HOME("主页"),
    APPS("应用管理"),
    TEMPLATES("模板管理"),
    LOGS("日志"),
    SETTINGS("设置")
}

@Composable
private fun AppListVisibilityScreen(context: Context, onBack: () -> Unit) {
    var page by remember { mutableStateOf(VisibilityPage.HOME) }
    var config by remember { mutableStateOf(runCatching { AppListVisibilityStore.load(context) }.getOrDefault(AppVisibilityConfig())) }
    val apps = remember { mutableStateListOf<VisibilityApp>() }
    var search by remember { mutableStateOf("") }
    var selectedCaller by remember { mutableStateOf<VisibilityApp?>(null) }
    var selectedTemplate by remember { mutableStateOf<String?>(null) }
    var logs by remember { mutableStateOf("") }
    var serviceAvailable by remember { mutableStateOf(AppListVisibilityStore.isServiceAvailable(context)) }
    var statusMessage by remember { mutableStateOf("") }

    fun persist(next: AppVisibilityConfig) {
        runCatching {
            AppListVisibilityStore.save(context, next)
            config = next
            statusMessage = "配置已保存并同步"
        }.onFailure {
            statusMessage = "保存失败：${it.message ?: "Thanox 服务不可用"}"
        }
    }

    LaunchedEffect(Unit) {
        runCatching {
            @Suppress("DEPRECATION")
            val installed = context.packageManager.getInstalledApplications(0)
            apps.clear()
            apps.addAll(installed.map {
                VisibilityApp(
                    packageName = it.packageName,
                    label = runCatching { it.loadLabel(context.packageManager).toString() }.getOrDefault(it.packageName),
                    isSystem = it.flags and ApplicationInfo.FLAG_SYSTEM != 0
                )
            }.distinctBy { it.packageName }.sortedWith(compareBy<VisibilityApp>({ it.label.lowercase() }, { it.packageName })))
        }.onFailure {
            statusMessage = "读取应用列表失败：${it.message}"
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("隐藏应用") },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            ScrollableTabRow(selectedTabIndex = page.ordinal) {
                VisibilityPage.entries.forEach { item ->
                    Tab(
                        selected = page == item,
                        onClick = { page = item },
                        text = { Text(item.title) }
                    )
                }
            }
            when (page) {
                VisibilityPage.HOME -> HomePage(
                    context = context,
                    serviceAvailable = serviceAvailable,
                    statusMessage = statusMessage,
                    onRefresh = {
                        serviceAvailable = AppListVisibilityStore.isServiceAvailable(context)
                        statusMessage = if (serviceAvailable) "Thanox 服务已连接" else "Thanox 服务不可用"
                    },
                    onGoApps = { page = VisibilityPage.APPS },
                    onGoTemplates = { page = VisibilityPage.TEMPLATES }
                )
                VisibilityPage.APPS -> {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        label = { Text("搜索应用名称或包名") },
                        singleLine = true
                    )
                    LazyColumn {
                        val filtered = apps.filter {
                            search.isBlank() || it.label.contains(search, true) || it.packageName.contains(search, true)
                        }.sortedByDescending { config.scope.containsKey(it.packageName) }
                        items(filtered, key = { it.packageName }) { app ->
                            Column(
                                Modifier.fillMaxWidth().clickable { selectedCaller = app }.padding(horizontal = 16.dp, vertical = 12.dp)
                            ) {
                                Text(app.label, style = MaterialTheme.typography.titleMedium)
                                Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                                val appConfig = config.scope[app.packageName]
                                if (appConfig != null) {
                                    Text(
                                        if (appConfig.useWhitelist) "白名单模式" else "黑名单模式",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
                VisibilityPage.TEMPLATES -> TemplatePage(
                    apps = apps,
                    config = config,
                    onSave = ::persist,
                    onEdit = { selectedTemplate = it }
                )
                VisibilityPage.LOGS -> LogsPage(
                    context = context,
                    logs = logs,
                    onRefresh = {
                        logs = runCatching {
                            ThanosManager.from(context).prefManager.getString(AppListVisibilityStore.LOG_KEY, "")
                        }.getOrDefault("无法读取日志")
                    },
                    onClear = {
                        runCatching {
                            ThanosManager.from(context).prefManager.putString(AppListVisibilityStore.LOG_KEY, "")
                            logs = ""
                        }
                    }
                )
                VisibilityPage.SETTINGS -> SettingsPage(
                    context = context,
                    filterCount = AppListVisibilityStore.filterCount(context),
                    hookActive = AppListVisibilityStore.hookActive(context),
                    onExport = { statusMessage = "配置备份：${config.templates.size} 个模板，${config.scope.size} 条应用规则" }
                )
            }
            if (statusMessage.isNotBlank()) {
                Text(statusMessage, modifier = Modifier.fillMaxWidth().padding(8.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    selectedCaller?.let { app ->
        AppRuleDialog(
            app = app,
            apps = apps,
            config = config,
            onDismiss = { selectedCaller = null },
            onSave = { updated ->
                val next = AppVisibilityConfig(
                    templates = LinkedHashMap(config.templates),
                    scope = LinkedHashMap(config.scope)
                )
                if (updated == null) next.scope.remove(app.packageName)
                else next.scope[app.packageName] = updated
                persist(next)
                selectedCaller = null
            }
        )
    }
    selectedTemplate?.let { name ->
        TemplateEditDialog(
            name = name,
            apps = apps,
            config = config,
            onDismiss = { selectedTemplate = null },
            onSave = { templateName, template, applied ->
                val next = AppVisibilityConfig(
                    templates = LinkedHashMap(config.templates),
                    scope = LinkedHashMap(config.scope.mapValues { (_, value) ->
                        value.copy(
                            applyTemplates = value.applyTemplates.toMutableSet(),
                            extraAppList = value.extraAppList.toMutableSet()
                        )
                    })
                )
                if (templateName == null) {
                    next.templates.remove(name)
                    next.scope.values.forEach { it.applyTemplates.remove(name) }
                } else {
                    if (templateName != name) {
                        next.templates.remove(name)
                        next.scope.values.forEach {
                            if (it.applyTemplates.remove(name)) it.applyTemplates.add(templateName)
                        }
                    }
                    next.templates[templateName] = template
                    next.scope.values.forEach { appConfig ->
                        appConfig.applyTemplates.remove(templateName)
                    }
                    applied.forEach { caller ->
                        val appConfig = next.scope.getOrPut(caller) { AppVisibilityAppConfig(useWhitelist = template.isWhitelist) }
                        if (appConfig.useWhitelist == template.isWhitelist) appConfig.applyTemplates.add(templateName)
                    }
                }
                persist(next)
                selectedTemplate = null
            }
        )
    }
}

@Composable
private fun HomePage(
    context: Context,
    serviceAvailable: Boolean,
    statusMessage: String,
    onRefresh: () -> Unit,
    onGoApps: () -> Unit,
    onGoTemplates: () -> Unit
) {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("模块状态", style = MaterialTheme.typography.titleMedium)
                Text(if (serviceAvailable) "Thanox 服务已连接" else "Thanox 服务未连接")
                Text(if (AppListVisibilityStore.hookActive(context)) "应用列表 Hook 已启用" else "应用列表 Hook 未启用")
                Text("累计过滤：${AppListVisibilityStore.filterCount(context)} 次")
                Button(onClick = onRefresh, modifier = Modifier.padding(top = 8.dp)) { Text("刷新状态") }
            }
        }
        Button(onClick = onGoApps, modifier = Modifier.fillMaxWidth()) { Text("应用管理") }
        Button(onClick = onGoTemplates, modifier = Modifier.fillMaxWidth()) { Text("模板管理") }
        Text("状态信息：$statusMessage", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun AppRuleDialog(
    app: VisibilityApp,
    apps: List<VisibilityApp>,
    config: AppVisibilityConfig,
    onDismiss: () -> Unit,
    onSave: (AppVisibilityAppConfig?) -> Unit
) {
    val original = config.scope[app.packageName]
    var enabled by remember(app.packageName) { mutableStateOf(original != null) }
    var whitelist by remember(app.packageName) { mutableStateOf(original?.useWhitelist ?: false) }
    var excludeSystem by remember(app.packageName) { mutableStateOf(original?.excludeSystemApps ?: true) }
    val templates = remember(app.packageName) {
        mutableStateListOf<String>().apply { addAll(original?.applyTemplates ?: emptySet()) }
    }
    val extras = remember(app.packageName) {
        mutableStateListOf<String>().apply { addAll(original?.extraAppList ?: emptySet()) }
    }
    var chooseExtras by remember { mutableStateOf(false) }
    var chooseTemplates by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(app.label) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("启用隐藏")
                    Spacer(Modifier.weight(1f))
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !whitelist, onClick = { whitelist = false; templates.clear(); extras.clear() }, label = { Text("黑名单") })
                    FilterChip(selected = whitelist, onClick = { whitelist = true; templates.clear(); extras.clear() }, label = { Text("白名单") })
                }
                if (whitelist) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("排除系统应用")
                        Spacer(Modifier.weight(1f))
                        Switch(checked = excludeSystem, onCheckedChange = { excludeSystem = it })
                    }
                }
                TextButton(onClick = { chooseTemplates = true }) {
                    Text("应用模板（${templates.size}）")
                }
                TextButton(onClick = { chooseExtras = true }) {
                    Text(if (whitelist) "额外可见应用（${extras.size}）" else "额外隐藏应用（${extras.size}）")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    if (!enabled) null
                    else AppVisibilityAppConfig(
                        useWhitelist = whitelist,
                        excludeSystemApps = excludeSystem,
                        applyTemplates = templates.toMutableSet(),
                        extraAppList = extras.toMutableSet()
                    )
                )
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
    if (chooseTemplates) {
        val compatible = config.templates.filterValues { it.isWhitelist == whitelist }.keys.toList()
        CheckListDialog("选择模板", compatible, templates.toSet(), {
            templates.clear()
            templates.addAll(it)
            chooseTemplates = false
        }, { chooseTemplates = false })
    }
    if (chooseExtras) {
        AppCheckListDialog(
            title = if (whitelist) "额外可见应用" else "额外隐藏应用",
            apps = apps,
            checked = extras.toSet(),
            onConfirm = {
                extras.clear()
                extras.addAll(it)
                chooseExtras = false
            },
            onDismiss = { chooseExtras = false }
        )
    }
}

@Composable
private fun TemplatePage(
    apps: List<VisibilityApp>,
    config: AppVisibilityConfig,
    onSave: (AppVisibilityConfig) -> Unit,
    onEdit: (String) -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onEdit("__new_blacklist__") }) { Text("新建黑名单") }
            Button(onClick = { onEdit("__new_whitelist__") }) { Text("新建白名单") }
        }
        LazyColumn {
            items(config.templates.keys.toList(), key = { it }) { name ->
                val item = config.templates[name]!!
                Column(Modifier.fillMaxWidth().clickable { onEdit(name) }.padding(16.dp)) {
                    Text(name, style = MaterialTheme.typography.titleMedium)
                    Text(if (item.isWhitelist) "白名单 · ${item.appList.size} 个目标应用" else "黑名单 · ${item.appList.size} 个目标应用")
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun TemplateEditDialog(
    name: String,
    apps: List<VisibilityApp>,
    config: AppVisibilityConfig,
    onDismiss: () -> Unit,
    onSave: (String?, AppVisibilityTemplate, Set<String>) -> Unit
) {
    val isNew = name == "__new_blacklist__" || name == "__new_whitelist__"
    val old = config.templates[name]
    var templateName by remember(name) { mutableStateOf(if (isNew) "" else name) }
    var whitelist by remember(name) { mutableStateOf(if (name == "__new_whitelist__") true else old?.isWhitelist ?: false) }
    val targets = remember(name) { mutableStateListOf<String>().apply { addAll(old?.appList ?: emptySet()) } }
    val applied = remember(name) {
        mutableStateListOf<String>().apply {
            addAll(config.scope.filterValues { name in it.applyTemplates }.keys)
        }
    }
    var targetDialog by remember { mutableStateOf(false) }
    var appliedDialog by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "新建模板" else "编辑模板") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = templateName, onValueChange = { templateName = it }, label = { Text("模板名称") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !whitelist, onClick = { whitelist = false }, label = { Text("黑名单") })
                    FilterChip(selected = whitelist, onClick = { whitelist = true }, label = { Text("白名单") })
                }
                TextButton(onClick = { targetDialog = true }) { Text("目标应用（${targets.size}）") }
                TextButton(onClick = { appliedDialog = true }) { Text("应用到请求应用（${applied.size}）") }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val resultName = templateName.trim()
                if (resultName.isNotBlank()) {
                    onSave(resultName, AppVisibilityTemplate(whitelist, targets.toMutableSet()), applied.toSet())
                }
            }) { Text("保存") }
        },
        dismissButton = {
            Row {
                if (!isNew) TextButton(onClick = { onSave(null, AppVisibilityTemplate(), emptySet()) }) { Text("删除") }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        }
    )
    if (targetDialog) {
        AppCheckListDialog(
            title = if (whitelist) "白名单目标应用" else "黑名单目标应用",
            apps = apps,
            checked = targets.toSet(),
            onConfirm = { targets.clear(); targets.addAll(it); targetDialog = false },
            onDismiss = { targetDialog = false }
        )
    }
    if (appliedDialog) {
        AppCheckListDialog(
            title = "应用此模板的请求应用",
            apps = apps,
            checked = applied.toSet(),
            onConfirm = { applied.clear(); applied.addAll(it); appliedDialog = false },
            onDismiss = { appliedDialog = false }
        )
    }
}

@Composable
private fun AppCheckListDialog(
    title: String,
    apps: List<VisibilityApp>,
    checked: Set<String>,
    onConfirm: (Set<String>) -> Unit,
    onDismiss: () -> Unit
) {
    var search by remember(title) { mutableStateOf("") }
    val selected = remember(title) { mutableStateListOf<String>().apply { addAll(checked) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(value = search, onValueChange = { search = it }, label = { Text("搜索应用") }, singleLine = true)
                LazyColumn(Modifier.height(360.dp)) {
                    items(apps.filter { search.isBlank() || it.label.contains(search, true) || it.packageName.contains(search, true) }, key = { it.packageName }) { app ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                if (app.packageName in selected) selected.remove(app.packageName) else selected.add(app.packageName)
                            }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = app.packageName in selected, onCheckedChange = {
                                if (it) selected.add(app.packageName) else selected.remove(app.packageName)
                            })
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(app.label)
                                Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(selected.toSet()) }) { Text("确定") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun CheckListDialog(
    title: String,
    choices: List<String>,
    checked: Set<String>,
    onConfirm: (Set<String>) -> Unit,
    onDismiss: () -> Unit
) {
    val selected = remember(title) { mutableStateListOf<String>().apply { addAll(checked) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                choices.forEach { item ->
                    Row(Modifier.fillMaxWidth().clickable {
                        if (item in selected) selected.remove(item) else selected.add(item)
                    }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = item in selected, onCheckedChange = {
                            if (it) selected.add(item) else selected.remove(item)
                        })
                        Text(item)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(selected.toSet()) }) { Text("确定") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun LogsPage(context: Context, logs: String, onRefresh: () -> Unit, onClear: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onRefresh) { Text("刷新") }
            TextButton(onClick = onClear) { Text("清空") }
        }
        Text(logs.ifBlank { "暂无日志或框架服务尚未写入日志。" }, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SettingsPage(context: Context, filterCount: Int, hookActive: Boolean, onExport: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("框架状态：${if (hookActive) "已启用" else "未启用"}")
        Text("累计过滤次数：$filterCount")
        Text("配置通过 Thanox PrefManager 保存，并在框架侧读取。")
        Button(onClick = onExport) { Text("查看配置概要") }
    }
}
