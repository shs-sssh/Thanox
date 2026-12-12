package com.shellsin.applistvisibility

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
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

private data class InstalledApp(val packageName: String, val label: String, val isSystem: Boolean)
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
    var showSystem by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<InstalledApp?>(null) }
    var message by remember { mutableStateOf("") }
    var templateName by remember { mutableStateOf("") }
    var logs by remember { mutableStateOf(ConfigStore.readLogs(context)) }

    fun save(next: VisibilityConfig) {
        runCatching {
            ConfigStore.save(context, next)
            config = next
            message = "配置已保存并同步到 system_server"
        }.onFailure { message = "保存失败：${it.message}" }
    }

    LaunchedEffect(Unit) {
        runCatching {
            @Suppress("DEPRECATION")
            val installed = context.packageManager.getInstalledApplications(PackageManager.GET_META_DATA)
            apps.clear()
            apps.addAll(installed.map {
                InstalledApp(
                    it.packageName,
                    runCatching { it.loadLabel(context.packageManager).toString() }.getOrDefault(it.packageName),
                    it.flags and ApplicationInfo.FLAG_SYSTEM != 0
                )
            }.distinctBy { it.packageName }.sortedBy { it.label.lowercase() })
        }.onFailure { message = "读取应用列表失败：${it.message}" }
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {\n                if (onBack != null) TextButton(onClick = onBack) { Text("返回") }\n                Text("隐藏应用列表", style = MaterialTheme.typography.headlineSmall)\n            }
            Text(if (ConfigStore.isHookActive(context)) "Hook：已加载" else "Hook：尚未报告加载状态")
            Text("累计过滤：${ConfigStore.filterCount(context)} 次", style = MaterialTheme.typography.bodySmall)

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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = showSystem, onCheckedChange = { showSystem = it })
                        Text("显示系统应用")
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(apps.filter {
                            (showSystem || !it.isSystem) &&
                                (it.label.contains(search, true) || it.packageName.contains(search, true))
                        }, key = { it.packageName }) { app ->
                            val rule = config.scope[app.packageName]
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
                    OutlinedTextField(
                        value = templateName, onValueChange = { templateName = it },
                        modifier = Modifier.fillMaxWidth(), label = { Text("模板名称") },
                        singleLine = true
                    )
                    Button(onClick = {
                        val name = templateName.trim()
                        if (name.isNotEmpty() && name !in config.templates) {
                            save(config.copy(templates = config.templates + (name to VisibilityTemplate())))
                            templateName = ""
                        }
                    }) { Text("新建空模板") }
                    LazyColumn {
                        items(config.templates.keys.toList()) { name ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(name, modifier = Modifier.weight(1f))
                                TextButton(onClick = {
                                    save(config.copy(templates = config.templates - name))
                                }) { Text("删除") }
                            }
                        }
                    }
                    Text("模板列表已建立；模板应用集合编辑将在下一轮补齐。")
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
                        Switch(checked = config.forceMountData, onCheckedChange = {
                            save(config.copy(forceMountData = it))
                        })
                    }
                    Text("日志上限：${config.maxLogSize} KB")
                    Text("配置保存在设备保护存储中。")
                }
            }
            if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
        }
    }

    selected?.let { app ->
        val old = config.scope[app.packageName] ?: AppRule()
        var whitelist by remember(app.packageName) { mutableStateOf(old.useWhitelist) }
        var excludeSystem by remember(app.packageName) { mutableStateOf(old.excludeSystemApps) }
        var extra by remember(app.packageName) { mutableStateOf(old.extraAppList.joinToString("\n")) }
        var templates by remember(app.packageName) { mutableStateOf(old.applyTemplates) }

        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(app.label) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("白名单模式", modifier = Modifier.weight(1f))
                        Switch(checked = whitelist, onCheckedChange = { whitelist = it })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("白名单排除系统应用", modifier = Modifier.weight(1f))
                        Switch(checked = excludeSystem, onCheckedChange = { excludeSystem = it })
                    }
                    Text("额外应用包名，每行一个")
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
                        extraAppList = extra.lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                    )
                    save(config.copy(scope = config.scope + (app.packageName to rule)))
                    selected = null
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = {
                    save(config.copy(scope = config.scope - app.packageName))
                    selected = null
                }) { Text("移除规则") }
            }
        )
    }
}
