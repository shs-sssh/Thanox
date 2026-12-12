package com.shellsin.applistvisibility

import android.app.AppOpsManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

internal data class HomeApp(
    val packageName: String,
    val label: String,
    val system: Boolean,
    val uid: Int
)

internal enum class AppListFilter(val title: String) {
    THIRD_PARTY("第三方应用"),
    SYSTEM("系统应用"),
    ALL("全部")
}

@Composable
internal fun AppTypeTabs(
    selected: AppListFilter,
    thirdPartyCount: Int,
    systemCount: Int,
    allCount: Int,
    onSelected: (AppListFilter) -> Unit
) {
    val counts = listOf(thirdPartyCount, systemCount, allCount)
    TabRow(selectedTabIndex = selected.ordinal) {
        AppListFilter.entries.forEachIndexed { index, filter ->
            Tab(
                selected = selected == filter,
                onClick = { onSelected(filter) },
                text = { Text("${filter.title} (${counts[index]})") }
            )
        }
    }
}

internal enum class FeatureEntry(val icon: String, val title: String, val summary: String) {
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
            FeatureStatusCard()
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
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
private fun FeatureStatusCard() {
    val context = LocalContext.current
    var serviceConnected by remember { mutableStateOf(ThanoxRemoteConfig.isConnected()) }
    var systemServerHook by remember { mutableStateOf(ConfigStore.isHookActive(context)) }
    var filteredCount by remember { mutableStateOf(ConfigStore.filterCount(context)) }
    var statusMessage by remember { mutableStateOf(ConfigStore.hookStatusMessage(context)) }

    LaunchedEffect(Unit) {
        while (true) {
            serviceConnected = ThanoxRemoteConfig.isConnected()
            systemServerHook = ConfigStore.isHookActive(context)
            filteredCount = ConfigStore.filterCount(context)
            statusMessage = ConfigStore.hookStatusMessage(context)
            delay(2_000L)
        }
    }

    val ready = serviceConnected && systemServerHook
    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text("运行状态", style = MaterialTheme.typography.titleMedium)
            Text(
                if (ready) "核心链路正常：管理服务已连接，system_server 已报告 Hook 安装完成"
                else "尚未确认完整运行：请检查 LSPosed 激活状态和 system_server 注入",
                style = MaterialTheme.typography.bodyMedium,
                color = if (ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            )
            Text("LSPosed 管理服务：${if (serviceConnected) "已连接" else "未连接"}", style = MaterialTheme.typography.bodySmall)
            Text("system_server Hook：${if (systemServerHook) "已报告加载" else "未报告加载"}", style = MaterialTheme.typography.bodySmall)
            Text("应用可见性过滤计数：$filteredCount", style = MaterialTheme.typography.bodySmall)
            if (statusMessage.isNotBlank()) {
                Text(statusMessage, style = MaterialTheme.typography.bodySmall)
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
    var appFilter by remember { mutableStateOf(AppListFilter.THIRD_PARTY) }
    var selectedApp by remember { mutableStateOf<HomeApp?>(null) }

    fun persist(next: ThanoxFeatureConfig) {
        runCatching {
            ThanoxFeatureConfigStore.save(context, next)
            config = next
            message = "配置已保存并同步"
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
                        (it.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0,
                        it.uid
                    )
                }
                .distinctBy { it.packageName }
                .sortedBy { it.label.lowercase() }
        }.onSuccess { apps = it }
            .onFailure { message = "读取应用列表失败：${it.message}" }
    }

    if (selectedApp != null) {
        AppFeatureDetailScreen(
            entry = entry,
            app = selectedApp!!,
            config = config,
            onSave = ::persist,
            onBack = { selectedApp = null }
        )
        return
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

    val thirdPartyCount = apps.count { !it.system }
    val systemCount = apps.size - thirdPartyCount
    val visibleApps = apps.filter { app ->
        val matchesType = when (appFilter) {
            AppListFilter.THIRD_PARTY -> !app.system
            AppListFilter.SYSTEM -> app.system
            AppListFilter.ALL -> true
        }
        matchesType && (app.label.contains(search, true) || app.packageName.contains(search, true))
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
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

            when (entry) {
                FeatureEntry.BACKGROUND_START -> Text(
                    "默认策略：所有应用默认允许。只有在应用详情中明确设为“拦截”的应用才会被拦截。",
                    style = MaterialTheme.typography.bodySmall
                )
                FeatureEntry.BACKGROUND_RUNNING -> {
                    Text("未加入保留名单的普通应用会在息屏延迟后进入清理判断。")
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
                FeatureEntry.TASK_CLEANUP -> {
                    Text("只处理在应用详情中启用任务清理的应用。")
                    SkipOption("跳过有通知的应用", config.taskSkipNotifications) { persist(config.copy(taskSkipNotifications = it)) }
                    SkipOption("跳过有音频焦点的应用", config.taskSkipAudioFocus) { persist(config.copy(taskSkipAudioFocus = it)) }
                    SkipOption("跳过 VPN 应用", config.taskSkipVpn) { persist(config.copy(taskSkipVpn = it)) }
                }
                FeatureEntry.PERMISSIONS -> Text(
                    "进入应用详情后，选择该应用声明的 AppOps 操作项，再设置允许、忽略、拒绝、默认或仅前台模式。"
                )
                FeatureEntry.SMART_STANDBY -> {
                    Text("选择需要进入乖巧模式的应用，再设置后台服务处理方式。")
                    SkipOption("停止后台服务", config.standbyStopServices) { persist(config.copy(standbyStopServices = it)) }
                    SkipOption("解绑服务连接（有兼容性风险）", config.standbyUnbindServices) { persist(config.copy(standbyUnbindServices = it)) }
                    SkipOption("标记为非活跃", config.standbyMarkInactive) { persist(config.copy(standbyMarkInactive = it)) }
                    SkipOption("有通知时跳过", config.standbyBypassNotifications) { persist(config.copy(standbyBypassNotifications = it)) }
                    SkipOption("有可见窗口时跳过", config.standbyBypassVisibleWindows) { persist(config.copy(standbyBypassVisibleWindows = it)) }
                    SkipOption("阻止后台服务重启", config.standbyBlockServiceRestart) { persist(config.copy(standbyBlockServiceRestart = it)) }
                    Text(
                        "建议先保持“解绑服务连接”关闭。它会影响应用已建立的 ServiceConnection，部分应用可能因此失去后台功能。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                FeatureEntry.WAKE_LOCK -> Text("进入应用详情添加需要拦截的唤醒锁标签和 flags；同一应用可以分别处理不同标签。")
                FeatureEntry.SHORTCUTS -> Text("进入应用详情添加精确标签或正则表达式，只匹配动态快捷方式。")
                FeatureEntry.SENSORS -> Text("进入应用详情选择默认、启动后六秒或始终拦截，并按提示授予对应 Xposed 作用域。")
                FeatureEntry.PRIVACY -> Text("进入应用详情编辑设备标识、Android ID、电话卡与网络身份字段，并为目标应用申请作用域。")
                else -> Unit
            }

            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("搜索应用") },
                singleLine = true
            )
            AppTypeTabs(
                selected = appFilter,
                thirdPartyCount = thirdPartyCount,
                systemCount = systemCount,
                allCount = apps.size,
                onSelected = { appFilter = it }
            )
            Text("找到 ${visibleApps.size} 个应用", style = MaterialTheme.typography.bodySmall)
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                items(visibleApps, key = { it.packageName }) { app ->
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable { selectedApp = app }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(app.label, style = MaterialTheme.typography.titleMedium)
                                Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                                Text(featureAppStatus(entry, app, config), style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = { selectedApp = app }) { Text("设置") }
                        }
                    }
                }
            }
            if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
        }
    }
}

internal fun featureAppStatus(entry: FeatureEntry, app: HomeApp, config: ThanoxFeatureConfig): String {
    val pkg = app.packageName
    return when (entry) {
        FeatureEntry.BACKGROUND_START -> when {
            pkg in config.backgroundStartBlocked || "${app.uid / 100_000}:$pkg" in config.backgroundStartBlocked -> "当前策略：拦截"
            pkg in config.backgroundStartAllowed || "${app.uid / 100_000}:$pkg" in config.backgroundStartAllowed -> "当前策略：显式允许"
            else -> "当前策略：默认允许"
        }
        FeatureEntry.BACKGROUND_RUNNING -> if (pkg in config.backgroundRunningKeep || "${app.uid / 100_000}:$pkg" in config.backgroundRunningKeep) "已加入后台保留名单" else "未保留（符合清理条件时处理）"
        FeatureEntry.TASK_CLEANUP -> if (pkg in config.taskCleanupPackages || "${app.uid / 100_000}:$pkg" in config.taskCleanupPackages) "已启用移除任务后清理" else "未启用任务清理"
        FeatureEntry.PERMISSIONS -> "${config.appOps[pkg]?.size ?: 0} 条 AppOps 策略"
        FeatureEntry.SMART_STANDBY -> if (pkg in config.smartStandbyPackages || "${app.uid / 100_000}:$pkg" in config.smartStandbyPackages) "已加入乖巧模式" else "未加入乖巧模式"
        FeatureEntry.WAKE_LOCK -> "${config.wakeLockRules[pkg]?.size ?: 0} 条唤醒锁规则"
        FeatureEntry.SHORTCUTS -> if (pkg in config.shortcutPackages) "已启用快捷方式净化" else "未启用快捷方式净化"
        FeatureEntry.SENSORS -> when (config.sensorModes[pkg]) {
            FeaturePolicyEngine.SensorMode.ON_START.value -> "启动后六秒拦截"
            FeaturePolicyEngine.SensorMode.ALWAYS.value -> "始终拦截"
            else -> "默认模式（不拦截）"
        }
        FeatureEntry.PRIVACY -> if (pkg in config.identityProfileByPackage) "已绑定隐匿配置" else "未绑定隐匿配置"
        else -> ""
    }
}

@Composable
internal fun SkipOption(title: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChecked)
    }
}

private data class AppOpItem(val code: Int, val name: String)

private fun declaredAppOps(context: android.content.Context, packageName: String): List<AppOpItem> {
    return runCatching {
        @Suppress("DEPRECATION")
        val permissions = context.packageManager.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty()
        val permissionToOp = AppOpsManager::class.java.getMethod("permissionToOp", String::class.java)
        val strOpToOp = AppOpsManager::class.java.getDeclaredMethod("strOpToOp", String::class.java)
            .apply { isAccessible = true }
        val opToSwitch = AppOpsManager::class.java.getDeclaredMethod("opToSwitch", Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
        permissions.mapNotNull { permission ->
            val opName = permissionToOp.invoke(null, permission) as? String ?: return@mapNotNull null
            val rawCode = (strOpToOp.invoke(null, opName) as? Number)?.toInt() ?: return@mapNotNull null
            val switchCode = (opToSwitch.invoke(null, rawCode) as? Number)?.toInt() ?: rawCode
            AppOpItem(switchCode, opName)
        }.distinctBy { it.code }.sortedBy { it.code }
    }.getOrDefault(emptyList())
}

private val appOpModes = listOf(
    AppOpMode(0, "允许"),
    AppOpMode(1, "忽略"),
    AppOpMode(2, "拒绝"),
    AppOpMode(3, "默认"),
    AppOpMode(4, "仅前台")
)

private data class AppOpMode(val value: Int, val label: String)

@Composable
private fun AppFeatureDetailScreen(
    entry: FeatureEntry,
    app: HomeApp,
    config: ThanoxFeatureConfig,
    onSave: (ThanoxFeatureConfig) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var message by remember(app.packageName, entry) { mutableStateOf("") }
    var tag by remember(app.packageName) { mutableStateOf("") }
    var flagsText by remember(app.packageName) { mutableStateOf("1") }
    var shortcutLabel by remember(app.packageName) { mutableStateOf("") }
    var shortcutRegex by remember(app.packageName) { mutableStateOf(false) }
    var identityValues by remember(app.packageName, config.identityProfiles) {
        mutableStateOf(
            config.identityProfiles.firstOrNull { it.id == "default" }?.values.orEmpty().toMutableMap()
        )
    }
    var appOps by remember(app.packageName) { mutableStateOf<List<AppOpItem>>(emptyList()) }
    var scopeMessage by remember(app.packageName) { mutableStateOf("") }

    LaunchedEffect(app.packageName, entry) {
        if (entry == FeatureEntry.PERMISSIONS) appOps = declaredAppOps(context, app.packageName)
    }

    fun update(next: ThanoxFeatureConfig) {
        onSave(next)
    }

    fun toggleSet(current: Set<String>, enabled: Boolean): Set<String> =
        if (enabled) current + app.packageName else current - app.packageName

    fun requestScope() {
        ThanoxRemoteConfig.requestScope(app.packageName) { approved, result ->
            scopeMessage = if (approved) "作用域已授权" else "作用域未授权：$result"
        }
    }

    Scaffold { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("返回") }
                Column {
                    Text(app.label, style = MaterialTheme.typography.titleLarge)
                    Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                    Text(if (app.system) "系统应用" else "第三方应用", style = MaterialTheme.typography.bodySmall)
                }
            }

            when (entry) {
                FeatureEntry.BACKGROUND_START -> {
                    val blocked = app.packageName in config.backgroundStartBlocked
                    val allowed = app.packageName in config.backgroundStartAllowed
                    Text("默认策略：允许。此设置只影响该应用作为后台启动目标时的处理。")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("拦截该应用的后台启动", Modifier.weight(1f))
                        Switch(
                            checked = blocked,
                            onCheckedChange = {
                                update(config.copy(
                                    backgroundStartBlocked = if (it) config.backgroundStartBlocked + app.packageName else config.backgroundStartBlocked - app.packageName,
                                    backgroundStartAllowed = config.backgroundStartAllowed - app.packageName
                                ))
                            }
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("显式允许该应用", Modifier.weight(1f))
                        Switch(
                            checked = allowed,
                            onCheckedChange = {
                                update(config.copy(
                                    backgroundStartAllowed = if (it) config.backgroundStartAllowed + app.packageName else config.backgroundStartAllowed - app.packageName,
                                    backgroundStartBlocked = config.backgroundStartBlocked - app.packageName
                                ))
                            }
                        )
                    }
                }
                FeatureEntry.BACKGROUND_RUNNING -> {
                    val keep = app.packageName in config.backgroundRunningKeep
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("加入息屏保留名单", Modifier.weight(1f))
                        Switch(keep, onCheckedChange = {
                            update(config.copy(backgroundRunningKeep = toggleSet(config.backgroundRunningKeep, it)))
                        })
                    }
                    Text("关闭开关后，该应用会按全局息屏清理条件处理。")
                }
                FeatureEntry.TASK_CLEANUP -> {
                    val selected = app.packageName in config.taskCleanupPackages
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("从最近任务移除后清理", Modifier.weight(1f))
                        Switch(selected, onCheckedChange = {
                            update(config.copy(taskCleanupPackages = toggleSet(config.taskCleanupPackages, it)))
                        })
                    }
                }
                FeatureEntry.PERMISSIONS -> {
                    Text("只列出应用在 Manifest 中声明、且能映射到 AppOps 的操作。修改后通过模块策略拦截读取结果。")
                    if (appOps.isEmpty()) {
                        Text("没有读取到可映射的 AppOps 操作。系统权限或 Android 版本可能影响可见项目。")
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        appOps.forEach { op ->
                            val mode = config.appOps[app.packageName]?.firstOrNull { it.op == op.code }?.mode ?: 3
                            val current = appOpModes.firstOrNull { it.value == mode } ?: appOpModes[3]
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.fillMaxWidth().padding(10.dp)) {
                                    Text(op.name, style = MaterialTheme.typography.bodyMedium)
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text("当前策略：${current.label}", Modifier.weight(1f))
                                        TextButton(onClick = {
                                            val nextMode = appOpModes[(appOpModes.indexOf(current) + 1) % appOpModes.size]
                                            val rules = config.appOps[app.packageName].orEmpty()
                                                .filterNot { it.op == op.code } + AppOpRule(op.code, nextMode.value)
                                            update(config.copy(appOps = config.appOps + (app.packageName to rules)))
                                        }) { Text("切换模式") }
                                        TextButton(onClick = {
                                            val rules = config.appOps[app.packageName].orEmpty().filterNot { it.op == op.code }
                                            val next = if (rules.isEmpty()) config.appOps - app.packageName else config.appOps + (app.packageName to rules)
                                            update(config.copy(appOps = next))
                                        }) { Text("恢复默认") }
                                    }
                                    Text("模式顺序：允许 → 忽略 → 拒绝 → 默认 → 仅前台", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
                FeatureEntry.SMART_STANDBY -> {
                    val selected = app.packageName in config.smartStandbyPackages
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("加入乖巧模式", Modifier.weight(1f))
                        Switch(selected, onCheckedChange = {
                            update(config.copy(smartStandbyPackages = toggleSet(config.smartStandbyPackages, it)))
                        })
                    }
                    Text("后台操作由全局选项控制。建议先只启用“标记为非活跃”，再逐项测试停止服务。")
                }
                FeatureEntry.WAKE_LOCK -> {
                    OutlinedTextField(tag, { tag = it }, Modifier.fillMaxWidth(), label = { Text("唤醒锁标签") }, singleLine = true)
                    OutlinedTextField(flagsText, { flagsText = it }, Modifier.fillMaxWidth(), label = { Text("Flags（十进制或 0x 十六进制）" ) }, singleLine = true)
                    Button(onClick = {
                        val flags = parseFlags(flagsText)
                        if (tag.isBlank() || flags == null) message = "请填写有效标签和 flags"
                        else {
                            val rules = config.wakeLockRules[app.packageName].orEmpty()
                                .filterNot { it.tag == tag.trim() && it.flags == flags } +
                                WakeLockRule(tag.trim(), flags, true)
                            update(config.copy(wakeLockRules = config.wakeLockRules + (app.packageName to rules)))
                            tag = ""
                            message = "唤醒锁规则已添加"
                        }
                    }) { Text("添加拦截规则") }
                    config.wakeLockRules[app.packageName].orEmpty().forEach { rule ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(rule.tag)
                                Text("flags=0x${rule.flags.toString(16)}", style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(rule.blocked, onCheckedChange = { blocked ->
                                val rows = config.wakeLockRules[app.packageName].orEmpty().map {
                                    if (it == rule) it.copy(blocked = blocked) else it
                                }
                                update(config.copy(wakeLockRules = config.wakeLockRules + (app.packageName to rows)))
                            })
                            TextButton(onClick = {
                                val rows = config.wakeLockRules[app.packageName].orEmpty() - rule
                                val next = if (rows.isEmpty()) config.wakeLockRules - app.packageName else config.wakeLockRules + (app.packageName to rows)
                                update(config.copy(wakeLockRules = next))
                            }) { Text("删除") }
                        }
                    }
                }
                FeatureEntry.SHORTCUTS -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("启用快捷方式净化", Modifier.weight(1f))
                        Switch(app.packageName in config.shortcutPackages, onCheckedChange = {
                            update(config.copy(shortcutPackages = toggleSet(config.shortcutPackages, it)))
                        })
                    }
                    OutlinedTextField(shortcutLabel, { shortcutLabel = it }, Modifier.fillMaxWidth(), label = { Text(if (shortcutRegex) "正则表达式" else "精确标签") })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("按正则匹配", Modifier.weight(1f))
                        Switch(shortcutRegex, onCheckedChange = { shortcutRegex = it })
                    }
                    Button(onClick = {
                        if (shortcutLabel.isBlank()) message = "标签不能为空"
                        else {
                            val previous = config.shortcutRules.firstOrNull { it.packageName == app.packageName }
                                ?: ShortcutRule(app.packageName, emptySet(), emptySet())
                            val nextRule = if (shortcutRegex) previous.copy(labelRegexes = previous.labelRegexes + shortcutLabel.trim())
                                else previous.copy(exactLabels = previous.exactLabels + shortcutLabel.trim())
                            update(config.copy(shortcutRules = config.shortcutRules.filterNot { it.packageName == app.packageName } + nextRule))
                            shortcutLabel = ""
                            message = "快捷方式规则已添加"
                        }
                    }) { Text("添加标签规则") }
                    val rule = config.shortcutRules.firstOrNull { it.packageName == app.packageName }
                        ?: ShortcutRule(app.packageName, emptySet(), emptySet())
                    rule.exactLabels.forEach { label ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(label, Modifier.weight(1f))
                            TextButton(onClick = {
                                val next = rule.copy(exactLabels = rule.exactLabels - label)
                                update(config.copy(shortcutRules = config.shortcutRules.filterNot { it.packageName == app.packageName } + next))
                            }) { Text("删除") }
                        }
                    }
                    rule.labelRegexes.forEach { pattern ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("正则：$pattern", Modifier.weight(1f))
                            TextButton(onClick = {
                                val next = rule.copy(labelRegexes = rule.labelRegexes - pattern)
                                update(config.copy(shortcutRules = config.shortcutRules.filterNot { it.packageName == app.packageName } + next))
                            }) { Text("删除") }
                        }
                    }
                }
                FeatureEntry.SENSORS -> {
                    val mode = config.sensorModes[app.packageName] ?: 0
                    Text("传感器拦截模式")
                    listOf(
                        0 to "默认（不拦截）",
                        1 to "启动后前六秒拦截",
                        2 to "始终拦截"
                    ).forEach { (value, title) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(title, Modifier.weight(1f))
                            Switch(mode == value, onCheckedChange = { checked ->
                                val next = if (checked) config.sensorModes + (app.packageName to value) else config.sensorModes - app.packageName
                                update(config.copy(sensorModes = next))
                                if (checked && value != 0) requestScope()
                            })
                        }
                    }
                    Text("作用域状态：${scopeMessage.ifBlank { "尚未检查" }}", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = ::requestScope) { Text("请求 Xposed 作用域") }
                }
                FeatureEntry.PRIVACY -> {
                    val fields = listOf(
                        "device_id" to "设备序列号",
                        "android_id" to "Android ID",
                        "line1_number" to "本机号码",
                        "sim_serial" to "SIM 序列号",
                        "sim_country_iso" to "SIM 国家代码",
                        "sim_operator" to "SIM 运营商代码",
                        "sim_operator_name" to "SIM 运营商名称",
                        "network_country_iso" to "网络国家代码",
                        "network_operator" to "网络运营商代码",
                        "network_operator_name" to "网络运营商名称",
                        "imei_0" to "IMEI 0",
                        "imei_1" to "IMEI 1",
                        "imei_2" to "IMEI 2",
                        "meid_0" to "MEID 0",
                        "meid_1" to "MEID 1",
                        "meid_2" to "MEID 2"
                    )
                    fields.forEach { (key, label) ->
                        OutlinedTextField(
                            value = identityValues[key].orEmpty(),
                            onValueChange = { identityValues = identityValues.toMutableMap().apply { if (it.isBlank()) remove(key) else put(key, it) } },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text(label) },
                            singleLine = true
                        )
                    }
                    Button(onClick = {
                        val profiles = config.identityProfiles.filterNot { it.id == "default" } +
                            IdentityProfile("default", "默认隐匿配置", identityValues.filterValues { it.isNotBlank() })
                        update(config.copy(
                            privacyEnabled = config.privacyEnabled,
                            identityProfiles = profiles,
                            identityProfileByPackage = config.identityProfileByPackage + (app.packageName to "default")
                        ))
                        requestScope()
                        message = "隐匿配置已保存"
                    }) { Text("保存并绑定到此应用") }
                    Text("作用域状态：${scopeMessage.ifBlank { "尚未检查" }}", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = ::requestScope) { Text("请求 Xposed 作用域") }
                    Text("未填写的字段保持设备原始值。不同应用当前共用“默认隐匿配置”。", style = MaterialTheme.typography.bodySmall)
                }
                else -> Unit
            }

            if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun parseFlags(value: String): Int? = runCatching {
    val text = value.trim()
    if (text.startsWith("0x", true)) text.substring(2).toLong(16).toInt() else text.toInt()
}.getOrNull()

@Composable
private fun AllAppsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<HomeApp>>(emptyList()) }
    var search by remember { mutableStateOf("") }
    var appFilter by remember { mutableStateOf(AppListFilter.THIRD_PARTY) }

    LaunchedEffect(Unit) {
        runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getInstalledApplications(PackageManager.GET_META_DATA)
                .map {
                    HomeApp(
                        it.packageName,
                        runCatching { it.loadLabel(context.packageManager).toString() }.getOrDefault(it.packageName),
                        (it.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0,
                        it.uid
                    )
                }
                .distinctBy { it.packageName }
                .sortedBy { it.label.lowercase() }
        }.onSuccess { apps = it }
    }

    val thirdPartyCount = apps.count { !it.system }
    val systemCount = apps.size - thirdPartyCount
    val visibleApps = apps.filter { app ->
        val matchesType = when (appFilter) {
            AppListFilter.THIRD_PARTY -> !app.system
            AppListFilter.SYSTEM -> app.system
            AppListFilter.ALL -> true
        }
        matchesType && (app.label.contains(search, true) || app.packageName.contains(search, true))
    }

    Scaffold { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("返回") }
                Text("查看全部应用", style = MaterialTheme.typography.headlineSmall)
            }
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("搜索应用") },
                singleLine = true
            )
            AppTypeTabs(
                selected = appFilter,
                thirdPartyCount = thirdPartyCount,
                systemCount = systemCount,
                allCount = apps.size,
                onSelected = { appFilter = it }
            )
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(visibleApps, key = { it.packageName }) { app ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(app.label, style = MaterialTheme.typography.titleMedium)
                            Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                            Text(if (app.system) "系统应用" else "第三方应用", style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = {
                                    context.packageManager.getLaunchIntentForPackage(app.packageName)?.let(context::startActivity)
                                }) { Text("启动") }
                                TextButton(onClick = {
                                    val intent = Intent(
                                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.parse("package:${app.packageName}")
                                    )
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
