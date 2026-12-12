package com.shellsin.applistvisibility

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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

private data class HomeApp(val packageName: String, val label: String, val system: Boolean)

private enum class FeatureEntry(val icon: String, val title: String, val summary: String) {
    BACKGROUND_START("🚀", "后台启动", "控制应用从后台发起活动、广播和服务启动"),
    BACKGROUND_RUNNING("🌙", "后台运行", "息屏后按规则清理后台应用并保留指定应用"),
    TASK_CLEANUP("🧹", "任务清理", "从最近任务移除应用后执行清理"),
    PERMISSIONS("🔐", "权限管理", "按应用管理 AppOps 权限模式"),
    SMART_STANDBY("🐾", "乖巧模式", "应用进入后台时执行服务和待机规则"),
    WAKE_LOCK("⏱️", "唤醒拦截", "按应用、标签和标志位管理唤醒锁"),
    SHORTCUTS("🧼", "净化快捷方式", "按标签规则清理应用动态快捷方式"),
    SENSORS("📡", "关闭传感器", "按应用设置启动前六秒或始终拦截"),
    PRIVACY("🕶️", "隐匿", "按应用套用设备与 SIM 身份字段配置"),
    APP_VISIBILITY("🙈", "隐藏应用列表", "管理其他应用可见的应用列表"),
    ALL_APPS("📱", "查看全部应用", "查看已安装应用并打开应用信息或启动应用")
}

@Composable
internal fun ThanoxHome() {
    var selected by remember { mutableStateOf<FeatureEntry?>(null) }
    BackHandler(enabled = selected != null) { selected = null }
    when (selected) {
        null -> HomeMenu(onSelect = { selected = it })
        FeatureEntry.APP_VISIBILITY -> VisibilityScreen(onBack = { selected = null })
        FeatureEntry.ALL_APPS -> AllAppsScreen(onBack = { selected = null })
        else -> selected?.let { FeatureSettingsScreen(it, onBack = { selected = null }) }
    }
}

@Composable
private fun HomeMenu(onSelect: (FeatureEntry) -> Unit) {
    Scaffold { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Thanox", style = MaterialTheme.typography.headlineMedium)
            Text("系统功能管理", style = MaterialTheme.typography.bodyMedium)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(FeatureEntry.entries) { item ->
                    Card(modifier = Modifier.fillMaxWidth().clickable { onSelect(item) }) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(item.icon, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(end = 14.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(item.title, style = MaterialTheme.typography.titleMedium)
                                Text(item.summary, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FeatureSettingsScreen(entry: FeatureEntry, onBack: () -> Unit) {
    val context = LocalContext.current
    var config by remember { mutableStateOf(ThanoxFeatureConfigStore.load(context)) }
    var apps by remember { mutableStateOf<List<HomeApp>>(emptyList()) }
    var search by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }

    fun persist(next: ThanoxFeatureConfig) {
        runCatching {
            ThanoxFeatureConfigStore.save(context, next)
            config = next
            message = "配置已保存"
        }.onFailure { message = "保存失败：${it.message}" }
    }

    LaunchedEffect(Unit) {
        runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getInstalledApplications(PackageManager.GET_META_DATA)
                .map {
                    HomeApp(
                        it.packageName,
                        runCatching { it.loadLabel(context.packageManager).toString() }.getOrDefault(it.packageName),
                        it.flags and ApplicationInfo.FLAG_SYSTEM != 0
                    )
                }.sortedBy { it.label.lowercase() }
        }.onSuccess { apps = it }
    }

    val enabled = when (entry) {
        FeatureEntry.BACKGROUND_START -> config.backgroundStartEnabled
        FeatureEntry.BACKGROUND_RUNNING -> config.backgroundRunningEnabled
        FeatureEntry.TASK_CLEANUP -> config.taskCleanupEnabled
        FeatureEntry.PERMISSIONS -> config.appOpsEnabled
        FeatureEntry.SMART_STANDBY -> config.smartStandbyEnabled
        FeatureEntry.WAKE_LOCK -> config.wakeLockEnabled
        FeatureEntry.SHORTCUTS -> config.shortcutCleanerEnabled
        FeatureEntry.SENSORS -> config.sensorOffEnabled
        FeatureEntry.PRIVACY -> config.privacyEnabled
        else -> false
    }
    val privacyProfile = config.identityProfiles.firstOrNull { it.id == "default" }
    var identityValues by remember(privacyProfile) { mutableStateOf(privacyProfile?.values ?: emptyMap()) }
    var wakeLockPackage by remember { mutableStateOf("") }
    var wakeLockTag by remember { mutableStateOf("") }
    var wakeLockFlags by remember { mutableStateOf("1") }
    var appOpsPackage by remember { mutableStateOf("") }
    var appOpCode by remember { mutableStateOf("0") }
    var appOpMode by remember { mutableStateOf("1") }
    var shortcutPackage by remember { mutableStateOf("") }
    var shortcutLabel by remember { mutableStateOf("") }
    var shortcutRegex by remember { mutableStateOf(false) }

    val selectedPackages = when (entry) {
        FeatureEntry.BACKGROUND_START -> config.backgroundStartBlocked + config.backgroundStartAllowed
        FeatureEntry.BACKGROUND_RUNNING -> config.backgroundRunningKeep
        FeatureEntry.TASK_CLEANUP -> config.taskCleanupPackages
        FeatureEntry.PERMISSIONS -> config.appOps.keys
        FeatureEntry.SMART_STANDBY -> config.smartStandbyPackages
        FeatureEntry.WAKE_LOCK -> config.wakeLockRules.keys
        FeatureEntry.SHORTCUTS -> config.shortcutPackages
        FeatureEntry.SENSORS -> config.sensorModes.keys
        FeatureEntry.PRIVACY -> config.identityProfileByPackage.keys
        else -> emptySet()
    }

    fun setEnabled(value: Boolean) {
        persist(when (entry) {
            FeatureEntry.BACKGROUND_START -> config.copy(backgroundStartEnabled = value)
            FeatureEntry.BACKGROUND_RUNNING -> config.copy(backgroundRunningEnabled = value)
            FeatureEntry.TASK_CLEANUP -> config.copy(taskCleanupEnabled = value)
            FeatureEntry.PERMISSIONS -> config.copy(appOpsEnabled = value)
            FeatureEntry.SMART_STANDBY -> config.copy(smartStandbyEnabled = value)
            FeatureEntry.WAKE_LOCK -> config.copy(wakeLockEnabled = value)
            FeatureEntry.SHORTCUTS -> config.copy(shortcutCleanerEnabled = value)
            FeatureEntry.SENSORS -> config.copy(sensorOffEnabled = value)
            FeatureEntry.PRIVACY -> config.copy(privacyEnabled = value)
            else -> config
        })
    }

    fun togglePackage(pkg: String) {
        val has = pkg in selectedPackages
        persist(when (entry) {
            FeatureEntry.BACKGROUND_START -> config.copy(
                backgroundStartBlocked = if (has) config.backgroundStartBlocked - pkg else config.backgroundStartBlocked + pkg,
                backgroundStartAllowed = config.backgroundStartAllowed - pkg
            )
            FeatureEntry.BACKGROUND_RUNNING -> config.copy(
                backgroundRunningKeep = if (has) config.backgroundRunningKeep - pkg else config.backgroundRunningKeep + pkg
            )
            FeatureEntry.TASK_CLEANUP -> config.copy(
                taskCleanupPackages = if (has) config.taskCleanupPackages - pkg else config.taskCleanupPackages + pkg
            )
            FeatureEntry.PERMISSIONS -> config.copy(
                appOps = if (has) config.appOps - pkg else config.appOps + (pkg to emptyList())
            )
            FeatureEntry.SMART_STANDBY -> config.copy(
                smartStandbyPackages = if (has) config.smartStandbyPackages - pkg else config.smartStandbyPackages + pkg
            )
            FeatureEntry.WAKE_LOCK -> config.copy(
                wakeLockRules = if (has) config.wakeLockRules - pkg else config.wakeLockRules + (pkg to emptyList())
            )
            FeatureEntry.SHORTCUTS -> config.copy(
                shortcutPackages = if (has) config.shortcutPackages - pkg else config.shortcutPackages + pkg
            )
            FeatureEntry.SENSORS -> config.copy(
                sensorModes = if (has) config.sensorModes - pkg else config.sensorModes + (pkg to FeaturePolicyEngine.SensorMode.ALWAYS.value)
            )
            FeatureEntry.PRIVACY -> config.copy(
                identityProfiles = if (has || config.identityProfiles.any { it.id == "default" }) config.identityProfiles else config.identityProfiles + IdentityProfile("default", "默认隐匿配置", emptyMap()),
                identityProfileByPackage = if (has) config.identityProfileByPackage - pkg else config.identityProfileByPackage + (pkg to "default")
            )
            else -> config
        })
        if (!has && (entry == FeatureEntry.SENSORS || entry == FeatureEntry.PRIVACY || entry == FeatureEntry.SMART_STANDBY)) {
            ThanoxRemoteConfig.requestScope(pkg) { _, result -> message = result }
        }
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("返回") }
                Text(entry.title, style = MaterialTheme.typography.headlineSmall)
            }
            Text(entry.summary, style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("全局开关")
                    Text(if (enabled) "已启用" else "已关闭", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = enabled, onCheckedChange = ::setEnabled)
            }
            if (entry == FeatureEntry.BACKGROUND_RUNNING) {
                Text("息屏延迟：${config.backgroundRunningDelayMs / 1000} 秒")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { persist(config.copy(backgroundRunningDelayMs = 10_000)) }) { Text("10 秒") }
                    TextButton(onClick = { persist(config.copy(backgroundRunningDelayMs = 30_000)) }) { Text("30 秒") }
                    TextButton(onClick = { persist(config.copy(backgroundRunningDelayMs = 60_000)) }) { Text("60 秒") }
                }
                SkipOption("跳过前台应用", config.skipForeground) { persist(config.copy(skipForeground = it)) }
                SkipOption("跳过有音频焦点的应用", config.skipAudioFocus) { persist(config.copy(skipAudioFocus = it)) }
                SkipOption("跳过有通知的应用", config.skipNotifications) { persist(config.copy(skipNotifications = it)) }
                SkipOption("跳过最近任务中的应用", config.skipRecentTasks) { persist(config.copy(skipRecentTasks = it)) }
            }
            if (entry == FeatureEntry.TASK_CLEANUP) {
                SkipOption("跳过有通知的应用", config.taskSkipNotifications) { persist(config.copy(taskSkipNotifications = it)) }
                SkipOption("跳过有音频焦点的应用", config.taskSkipAudioFocus) { persist(config.copy(taskSkipAudioFocus = it)) }
                SkipOption("跳过 VPN 应用", config.taskSkipVpn) { persist(config.copy(taskSkipVpn = it)) }
            }
            if (entry == FeatureEntry.SMART_STANDBY) {
                SkipOption("停止后台服务", config.standbyStopServices) { persist(config.copy(standbyStopServices = it)) }
                SkipOption("解绑服务", config.standbyUnbindServices) { persist(config.copy(standbyUnbindServices = it)) }
                SkipOption("标记为非活跃", config.standbyMarkInactive) { persist(config.copy(standbyMarkInactive = it)) }
                SkipOption("有通知时跳过", config.standbyBypassNotifications) { persist(config.copy(standbyBypassNotifications = it)) }
                SkipOption("有可见窗口时跳过", config.standbyBypassVisibleWindows) { persist(config.copy(standbyBypassVisibleWindows = it)) }
                SkipOption("阻止后台服务重启", config.standbyBlockServiceRestart) { persist(config.copy(standbyBlockServiceRestart = it)) }
            }
            if (entry == FeatureEntry.SENSORS) {
                Text("传感器模式：默认 / 启动后六秒 / 始终关闭")
            }
            if (entry == FeatureEntry.PRIVACY) {
                Text("身份配置文件与字段编辑入口尚未接入；此处只保存应用选择。")
            }
            if (entry == FeatureEntry.SHORTCUTS) {
                Text("按应用配置需要清理的动态快捷方式标签；正则规则仅匹配动态快捷方式。")
                if (shortcutPackage.isNotBlank()) {
                    Text("当前应用：$shortcutPackage")
                    OutlinedTextField(value = shortcutLabel, onValueChange = { shortcutLabel = it }, modifier = Modifier.fillMaxWidth(), label = { Text(if (shortcutRegex) "标签正则表达式" else "精确标签") }, singleLine = true)
                    SkipOption("使用正则表达式", shortcutRegex) { shortcutRegex = it }
                    Button(onClick = {
                        if (shortcutLabel.isNotBlank()) {
                            val old = config.shortcutRules.firstOrNull { it.packageName == shortcutPackage } ?: ShortcutRule(shortcutPackage, emptySet(), emptySet())
                            val updated = if (shortcutRegex) old.copy(labelRegexes = old.labelRegexes + shortcutLabel) else old.copy(exactLabels = old.exactLabels + shortcutLabel)
                            persist(config.copy(shortcutRules = config.shortcutRules.filterNot { it.packageName == shortcutPackage } + updated))
                            shortcutLabel = ""
                        }
                    }) { Text("添加快捷方式规则") }
                    config.shortcutRules.firstOrNull { it.packageName == shortcutPackage }?.let { rules ->
                        (rules.exactLabels.map { it to false } + rules.labelRegexes.map { it to true }).forEach { (label, regex) ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text((if (regex) "正则：" else "精确：") + label, modifier = Modifier.weight(1f))
                                TextButton(onClick = {
                                    val updated = if (regex) rules.copy(labelRegexes = rules.labelRegexes - label) else rules.copy(exactLabels = rules.exactLabels - label)
                                    persist(config.copy(shortcutRules = config.shortcutRules.filterNot { it.packageName == shortcutPackage } + updated))
                                }) { Text("删除") }
                            }
                        }
                    }
                }
            }
            if (entry == FeatureEntry.PERMISSIONS) {
                Text("AppOps 模式：允许、忽略、拒绝、默认、前台。需在应用行中进一步配置操作项。")
            }
            OutlinedTextField(
                value = search, onValueChange = { search = it },
                modifier = Modifier.fillMaxWidth(), label = { Text("搜索应用") }, singleLine = true
            )
            Text("已选择 ${selectedPackages.size} 个应用", style = MaterialTheme.typography.bodySmall)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(apps.filter { it.label.contains(search, true) || it.packageName.contains(search, true) }, key = { it.packageName }) { app ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { togglePackage(app.packageName) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(app.label)
                            Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                        }
                        if (entry == FeatureEntry.BACKGROUND_START) {
                            val allowed = app.packageName in config.backgroundStartAllowed
                            TextButton(onClick = {
                                persist(config.copy(
                                    backgroundStartAllowed = if (allowed) config.backgroundStartAllowed - app.packageName else config.backgroundStartAllowed + app.packageName,
                                    backgroundStartBlocked = config.backgroundStartBlocked - app.packageName
                                ))
                            }) { Text(if (allowed) "设为拦截" else "设为允许") }
                        }
                        if (entry == FeatureEntry.SHORTCUTS && app.packageName in selectedPackages) {
                            TextButton(onClick = { shortcutPackage = app.packageName }) { Text("配置标签") }
                        }
                        if (entry == FeatureEntry.PERMISSIONS && app.packageName in selectedPackages) {
                            TextButton(onClick = { appOpsPackage = app.packageName }) { Text("设置操作") }
                        }
                        if (entry == FeatureEntry.WAKE_LOCK && app.packageName in selectedPackages) {
                            TextButton(onClick = { wakeLockPackage = app.packageName }) { Text("配置锁") }
                        }
                        if (entry == FeatureEntry.SENSORS && app.packageName in selectedPackages) {
                            val mode = config.sensorModes[app.packageName] ?: FeaturePolicyEngine.SensorMode.ALWAYS.value
                            TextButton(onClick = {
                                val next = if (mode == FeaturePolicyEngine.SensorMode.ALWAYS.value) FeaturePolicyEngine.SensorMode.ON_START.value else FeaturePolicyEngine.SensorMode.ALWAYS.value
                                persist(config.copy(sensorModes = config.sensorModes + (app.packageName to next)))
                            }) { Text(if (mode == FeaturePolicyEngine.SensorMode.ON_START.value) "启动六秒" else "始终关闭") }
                        }
                        Switch(checked = app.packageName in selectedPackages, onCheckedChange = { togglePackage(app.packageName) })
                    }
                }
            }
            if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SkipOption(title: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChecked)
    }
}

@Composable
private fun AllAppsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<HomeApp>>(emptyList()) }
    var search by remember { mutableStateOf("") }
    var showSystem by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getInstalledApplications(PackageManager.GET_META_DATA)
                .map {
                    HomeApp(
                        it.packageName,
                        runCatching { it.loadLabel(context.packageManager).toString() }.getOrDefault(it.packageName),
                        it.flags and ApplicationInfo.FLAG_SYSTEM != 0
                    )
                }.sortedBy { it.label.lowercase() }
        }.onSuccess { apps = it }
    }
    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("返回") }
                Text("查看全部应用", style = MaterialTheme.typography.headlineSmall)
            }
            OutlinedTextField(value = search, onValueChange = { search = it }, modifier = Modifier.fillMaxWidth(), label = { Text("搜索应用") }, singleLine = true)
            SkipOption("显示系统应用", showSystem) { showSystem = it }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(apps.filter { (showSystem || !it.system) && (it.label.contains(search, true) || it.packageName.contains(search, true)) }, key = { it.packageName }) { app ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(app.label, style = MaterialTheme.typography.titleMedium)
                            Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = {
                                    context.packageManager.getLaunchIntentForPackage(app.packageName)?.let(context::startActivity)
                                }) { Text("启动") }
                                TextButton(onClick = {
                                    val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.packageName}"))
                                    context.startActivity(intent)
                                }) { Text("应用信息") }
                            }
                        }
                    }
                }
            }
        }
    }
}
