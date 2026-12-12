package now.fortuitous.thanos.privacy

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.activity.compose.rememberLauncherForActivityResult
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

    private val backupConfig = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.openOutputStream(uri)?.bufferedWriter()?.use {
                    it.write(AppListVisibilityStore.exportConfig(this))
                } ?: error("无法创建配置文件")
            }.onSuccess {
                Toast.makeText(this, "配置已导出", Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(this, "导出失败：${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val restoreConfig = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val json = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: error("无法读取配置文件")
                AppListVisibilityStore.importConfig(this, json)
            }.onSuccess {
                Toast.makeText(this, "配置已导入并同步", Toast.LENGTH_SHORT).show()
                recreate()
            }.onFailure {
                Toast.makeText(this, "导入失败：${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val saveLogs = registerForActivityResult(ActivityResultContracts.CreateDocument("text/x-log")) { uri ->
        if (uri != null) {
            runCatching {
                val logs = ThanosManager.from(this).prefManager.getString(AppListVisibilityStore.LOG_KEY, "")
                contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(logs ?: "") }
                    ?: error("无法创建日志文件")
            }.onSuccess {
                Toast.makeText(this, "日志已保存", Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(this, "日志保存失败：${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                AppListVisibilityScreen(
                    context = this,
                    onBack = { finish() },
                    onBackup = { backupConfig.launch("Thanox_AppListVisibility.json") },
                    onRestore = { restoreConfig.launch(arrayOf("application/json", "text/*")) },
                    onSaveLogs = { saveLogs.launch("Thanox_AppListVisibility.log") }
                )
            }
        }
    }
}

private data class VisibilityApp(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val firstInstallTime: Long,
    val lastUpdateTime: Long
)

private enum class VisibilityPage(val title: String) {
    HOME("主页"),
    APPS("应用管理"),
    TEMPLATES("模板管理"),
    LOGS("日志"),
    SETTINGS("设置")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppListVisibilityScreen(
    context: Context,
    onBack: () -> Unit,
    onBackup: () -> Unit,
    onRestore: () -> Unit,
    onSaveLogs: () -> Unit
) {
    var page by remember { mutableStateOf(VisibilityPage.HOME) }
    var config by remember { mutableStateOf(runCatching { AppListVisibilityStore.load(context) }.getOrDefault(AppVisibilityConfig())) }
    val apps = remember { mutableStateListOf<VisibilityApp>() }
    var search by remember { mutableStateOf("") }
    var selectedCaller by remember { mutableStateOf<VisibilityApp?>(null) }
    var selectedTemplate by remember { mutableStateOf<String?>(null) }
    var logs by remember { mutableStateOf("") }
    var serviceAvailable by remember { mutableStateOf(AppListVisibilityStore.isServiceAvailable(context)) }
    var statusMessage by remember { mutableStateOf("") }
    var showSystemApps by remember { mutableStateOf(false) }
    var sortMode by remember { mutableStateOf(0) }
    var reverseAppOrder by remember { mutableStateOf(false) }
    var logLevel by remember { mutableStateOf(0) }
    var reverseLogs by remember { mutableStateOf(true) }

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
                val packageInfo = runCatching {
                    @Suppress("DEPRECATION")
                    context.packageManager.getPackageInfo(it.packageName, 0)
                }.getOrNull()
                VisibilityApp(
                    packageName = it.packageName,
                    label = runCatching { it.loadLabel(context.packageManager).toString() }.getOrDefault(it.packageName),
                    isSystem = it.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                    firstInstallTime = packageInfo?.firstInstallTime ?: 0L,
                    lastUpdateTime = packageInfo?.lastUpdateTime ?: 0L
                )
            }.distinctBy { it.packageName }.sortedWith(compareBy<VisibilityApp>({ it.label.lowercase() }, { it.packageName })))
        }.onFailure {
            statusMessage = "读取应用列表失败：${it.message}"
        }
    }

    LaunchedEffect(page) {
        when (page) {
            VisibilityPage.APPS -> {
                runCatching {
                    @Suppress("DEPRECATION")
                    val installed = context.packageManager.getInstalledApplications(0)
                    apps.clear()
                    apps.addAll(installed.map { info ->
                        val packageInfo = runCatching {
                            @Suppress("DEPRECATION")
                            context.packageManager.getPackageInfo(info.packageName, 0)
                        }.getOrNull()
                        VisibilityApp(
                            packageName = info.packageName,
                            label = runCatching { info.loadLabel(context.packageManager).toString() }
                                .getOrDefault(info.packageName),
                            isSystem = info.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                            firstInstallTime = packageInfo?.firstInstallTime ?: 0L,
                            lastUpdateTime = packageInfo?.lastUpdateTime ?: 0L
                        )
                    }.distinctBy { it.packageName }
                        .sortedWith(compareBy<VisibilityApp>({ it.label.lowercase() }, { it.packageName })))
                }.onFailure {
                    statusMessage = "读取应用列表失败：${it.message}"
                }
            }
            VisibilityPage.LOGS -> {
                logs = runCatching {
                    ThanosManager.from(context).prefManager.getString(AppListVisibilityStore.LOG_KEY, "")
                }.getOrDefault("无法读取日志")
            }
            else -> Unit
        }
    }

    val subPage = page == VisibilityPage.APPS || page == VisibilityPage.TEMPLATES
    val rootPages = listOf(VisibilityPage.HOME, VisibilityPage.LOGS, VisibilityPage.SETTINGS)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (subPage) page.title else "隐藏应用") },
                navigationIcon = {
                    if (subPage) TextButton(onClick = { page = VisibilityPage.HOME }) { Text("返回") }
                    else TextButton(onClick = onBack) { Text("关闭") }
                }
            )
        },
        bottomBar = {
            if (!subPage) {
                NavigationBar {
                    rootPages.forEach { item ->
                        NavigationBarItem(
                            selected = page == item,
                            onClick = { page = item },
                            icon = {},
                            label = { Text(item.title) }
                        )
                    }
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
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
                    onGoTemplates = { page = VisibilityPage.TEMPLATES },
                    onBackup = onBackup,
                    onRestore = onRestore,
                    onDetectionTest = {
                        val detector = context.packageManager.getLaunchIntentForPackage("icu.nullptr.applistdetector")
                        if (detector != null) {
                            context.startActivity(detector)
                        } else {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Dr-TSNG/ApplistDetector/releases"))
                            )
                        }
                    }
                )
                VisibilityPage.APPS -> {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        label = { Text("搜索应用名称或包名") },
                        singleLine = true
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("显示系统应用")
                        Spacer(Modifier.weight(1f))
                        Switch(checked = showSystemApps, onCheckedChange = { showSystemApps = it })
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FilterChip(selected = sortMode == 0, onClick = { sortMode = 0 }, label = { Text("名称") })
                        FilterChip(selected = sortMode == 1, onClick = { sortMode = 1 }, label = { Text("包名") })
                        FilterChip(selected = sortMode == 2, onClick = { sortMode = 2 }, label = { Text("安装时间") })
                        FilterChip(selected = sortMode == 3, onClick = { sortMode = 3 }, label = { Text("更新时间") })
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        FilterChip(
                            selected = reverseAppOrder,
                            onClick = { reverseAppOrder = !reverseAppOrder },
                            label = { Text("反向顺序") }
                        )
                    }
                    LazyColumn {
                        val filtered = apps.filter {
                            (showSystemApps || !it.isSystem) &&
                                (search.isBlank() || it.label.contains(search, true) || it.packageName.contains(search, true))
                        }.let { list ->
                            val sorted = when (sortMode) {
                                1 -> list.sortedBy { it.packageName }
                                2 -> list.sortedBy { it.firstInstallTime }
                                3 -> list.sortedBy { it.lastUpdateTime }
                                else -> list.sortedBy { it.label.lowercase() }
                            }
                            if (reverseAppOrder) sorted.reversed() else sorted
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
                    config = config,
                    onEdit = { selectedTemplate = it }
                )
                VisibilityPage.LOGS -> LogsPage(
                    logs = logs,
                    logLevel = logLevel,
                    reverse = reverseLogs,
                    onLevelChange = { logLevel = it },
                    onReverseChange = { reverseLogs = it },
                    onRefresh = {
                        logs = runCatching {
                            ThanosManager.from(context).prefManager.getString(AppListVisibilityStore.LOG_KEY, "")
                        }.getOrDefault("无法读取日志")
                    },
                    onSave = onSaveLogs,
                    onClear = {
                        runCatching {
                            ThanosManager.from(context).prefManager.putString(AppListVisibilityStore.LOG_KEY, "")
                            logs = ""
                        }
                    }
                )
                VisibilityPage.SETTINGS -> SettingsPage(
                    config = config,
                    filterCount = AppListVisibilityStore.filterCount(context),
                    hookActive = AppListVisibilityStore.hookActive(context),
                    onConfigChange = { next -> persist(next) }
                )
            }
            if (statusMessage.isNotBlank() && page != VisibilityPage.HOME) {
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
                val next = config.copy(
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
                val next = config.copy(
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
                        next.scope[caller]?.takeIf { it.useWhitelist == template.isWhitelist }
                            ?.applyTemplates?.add(templateName)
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
    onGoTemplates: () -> Unit,
    onBackup: () -> Unit,
    onRestore: () -> Unit,
    onDetectionTest: () -> Unit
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
        Button(onClick = onGoTemplates, modifier = Modifier.fillMaxWidth()) { Text("模板管理") }
        Button(onClick = onGoApps, modifier = Modifier.fillMaxWidth()) { Text("应用管理") }
        Button(onClick = onDetectionTest, modifier = Modifier.fillMaxWidth()) { Text("应用列表检测") }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onBackup, modifier = Modifier.weight(1f)) { Text("备份配置") }
            Button(onClick = onRestore, modifier = Modifier.weight(1f)) { Text("恢复配置") }
        }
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
    config: AppVisibilityConfig,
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
            addAll(config.scope.filterValues {
                name in it.applyTemplates && it.useWhitelist == (old?.isWhitelist ?: whitelist)
            }.keys)
        }
    }
    var targetDialog by remember { mutableStateOf(false) }
    var appliedDialog by remember { mutableStateOf(false) }
    var duplicateName by remember(name) { mutableStateOf(false) }
    var confirmDelete by remember(name) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "新建模板" else "编辑模板") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = templateName,
                    onValueChange = { templateName = it; duplicateName = false },
                    label = { Text("模板名称") },
                    singleLine = true
                )
                if (duplicateName) {
                    Text("模板名称已存在", color = MaterialTheme.colorScheme.error)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !whitelist,
                        enabled = isNew,
                        onClick = { whitelist = false },
                        label = { Text("黑名单") }
                    )
                    FilterChip(
                        selected = whitelist,
                        enabled = isNew,
                        onClick = { whitelist = true },
                        label = { Text("白名单") }
                    )
                }
                TextButton(onClick = { targetDialog = true }) { Text("目标应用（${targets.size}）") }
                TextButton(onClick = { appliedDialog = true }) { Text("应用到请求应用（${applied.size}）") }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val resultName = templateName.trim().ifBlank { if (isNew) "" else name }
                if (resultName.isBlank()) return@TextButton
                if (resultName != name && config.templates.containsKey(resultName)) {
                    duplicateName = true
                    return@TextButton
                }
                onSave(resultName, AppVisibilityTemplate(whitelist, targets.toMutableSet()), applied.toSet())
            }) { Text("保存") }
        },
        dismissButton = {
            Row {
                if (!isNew) TextButton(onClick = { confirmDelete = true }) { Text("删除") }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        }
    )
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除模板") },
            text = { Text("删除模板后，所有应用上的该模板关联也会移除。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onSave(null, AppVisibilityTemplate(), emptySet())
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } }
        )
    }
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
            apps = apps.filter { config.scope[it.packageName]?.useWhitelist == whitelist },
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
                    val filteredApps = apps
                        .filter { search.isBlank() || it.label.contains(search, true) || it.packageName.contains(search, true) }
                        .sortedByDescending { it.packageName in selected }
                    items(filteredApps, key = { it.packageName }) { app ->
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
private fun LogsPage(
    logs: String,
    logLevel: Int,
    reverse: Boolean,
    onLevelChange: (Int) -> Unit,
    onReverseChange: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onSave: () -> Unit,
    onClear: () -> Unit
) {
    val levelNames = listOf("调试", "信息", "警告", "错误")
    val filteredLogs = logs.lineSequence().filter { line ->
        val index = when {
            line.contains("[DEBUG]") -> 0
            line.contains("[INFO]") -> 1
            line.contains("[WARN]") -> 2
            line.contains("[ERROR]") -> 3
            else -> 0
        }
        index >= logLevel
    }.toList().let { if (reverse) it.reversed() else it }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onRefresh) { Text("刷新") }
            TextButton(onClick = onSave) { Text("保存") }
            TextButton(onClick = onClear) { Text("清空") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            levelNames.forEachIndexed { index, name ->
                FilterChip(
                    selected = logLevel == index,
                    onClick = { onLevelChange(index) },
                    label = { Text(name) }
                )
            }
            TextButton(onClick = { onReverseChange(!reverse) }) {
                Text(if (reverse) "最新在前" else "最旧在前")
            }
        }
        LazyColumn {
            items(filteredLogs) { line ->
                Text(line, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun SettingsPage(
    config: AppVisibilityConfig,
    filterCount: Int,
    hookActive: Boolean,
    onConfigChange: (AppVisibilityConfig) -> Unit
) {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("框架状态：${if (hookActive) "已启用" else "未启用"}")
        Text("累计过滤次数：$filterCount")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("详细日志")
            Spacer(Modifier.weight(1f))
            Switch(
                checked = config.detailLog,
                onCheckedChange = { onConfigChange(config.copy(detailLog = it)) }
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("强制挂载 data")
                    Text(
                        "对已启用隐藏规则的应用强制使用 app data isolation 兼容行为",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(
                    checked = config.forceMountData,
                    onCheckedChange = { onConfigChange(config.copy(forceMountData = it)) }
                )
            }
        }
        Text("日志最大容量")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(256, 512, 1024).forEach { size ->
                FilterChip(
                    selected = config.maxLogSize == size,
                    onClick = { onConfigChange(config.copy(maxLogSize = size)) },
                    label = { Text(if (size == 1024) "1M" else "${size}K") }
                )
            }
        }
        Text("配置通过 Thanox PrefManager 保存，并实时同步到 system_server。")
    }
}
