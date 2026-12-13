@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class
)

package com.shellsin.applistvisibility

import android.app.AppOpsManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

private data class PrivacyAccessRecord(
    val packageName: String,
    val userId: Int,
    val field: String,
    val timeMills: Long
)

private fun privacyFieldLabel(field: String): String = when (field) {
    "android_id" -> "Android ID"
    "device_id" -> "Device ID"
    "line1_number" -> "本机号码"
    "sim_serial" -> "SIM 卡序列号"
    "sim_country_iso" -> "SIM 国家代码"
    "sim_operator" -> "SIM 运营商代码"
    "sim_operator_name" -> "SIM 运营商名称"
    "network_country_iso" -> "网络国家代码"
    "network_operator" -> "网络运营商代码"
    "network_operator_name" -> "网络运营商名称"
    "serial" -> "设备序列号"
    else -> field
}

internal data class HomeApp(
    val packageName: String,
    val label: String,
    val system: Boolean,
    val uid: Int,
    val userId: Int = uid / 100_000
) {
    val key: String get() = "$userId:$packageName"
    val fullUid: Int get() = userId * 100_000 + uid % 100_000
}

private suspend fun loadHomeApps(context: android.content.Context): List<HomeApp> =
    withContext(Dispatchers.IO) {
        val snapshot = ConfigStore.installedApps(context)
        if (snapshot.isNotEmpty()) {
            snapshot.map { HomeApp(it.packageName, it.label, it.system, it.uid, it.userId) }
        } else {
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
                .distinctBy { it.key }
                .sortedBy { it.label.lowercase() }
        }
    }

internal enum class AppListFilter(val title: String) {
    THIRD_PARTY("第三方应用"),
    SYSTEM("系统应用"),
    ALL("全部应用")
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
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AppListFilter.entries.forEachIndexed { index, filter ->
            TextButton(
                onClick = { onSelected(filter) },
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    "${filter.title} (${counts[index]})",
                    color = if (selected == filter) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

private enum class AppSort(val title: String) {
    NAME("应用名称"),
    PACKAGE("包名"),
    TYPE("应用类型")
}

internal enum class FeatureEntry(val iconRes: Int, val title: String, val summary: String) {
    BACKGROUND_START(R.drawable.ic_feature_bg_start, "后台启动", "管理应用从后台发起的活动和广播"),
    BACKGROUND_RUNNING(R.drawable.ic_feature_bg_running, "后台运行", "设置息屏清理规则和后台保留名单"),
    TASK_CLEANUP(R.drawable.ic_feature_task_cleanup, "任务清理", "从最近任务移除应用后执行清理"),
    PERMISSIONS(R.drawable.ic_feature_permissions, "权限管理", "按权限分类管理 AppOps 模式"),
    SMART_STANDBY(R.drawable.ic_feature_standby, "乖巧模式", "管理应用进入后台后的服务和待机规则"),
    WAKE_LOCK(R.drawable.ic_feature_wakelock, "唤醒拦截", "按应用、标签和标志位管理唤醒锁"),
    SENSORS(R.drawable.ic_feature_sensor, "关闭传感器", "阻止指定应用注册传感器监听和读取传感器列表"),
    SHORTCUTS(R.drawable.ic_feature_shortcuts, "净化快捷方式", "按标签规则清理应用动态快捷方式"),
    PRIVACY(R.drawable.ic_feature_privacy, "隐匿", "按应用管理设备与 SIM 身份字段"),
    APP_VISIBILITY(R.drawable.ic_feature_privacy, "隐藏应用列表", "管理其他应用能够看到的应用"),
    ALL_APPS(R.drawable.ic_feature_apps, "查看全部应用", "查看已安装应用和应用信息")
}

private data class HomeFeatureGroup(val title: String, val entries: List<FeatureEntry>)

private val homeFeatureGroups = listOf(
    HomeFeatureGroup(
        "效率增强",
        listOf(
            FeatureEntry.BACKGROUND_START,
            FeatureEntry.BACKGROUND_RUNNING,
            FeatureEntry.TASK_CLEANUP,
            FeatureEntry.SMART_STANDBY
        )
    ),
    HomeFeatureGroup(
        "隐私安全",
        listOf(
            FeatureEntry.PERMISSIONS,
            FeatureEntry.PRIVACY,
            FeatureEntry.WAKE_LOCK,
            FeatureEntry.SENSORS
        )
    ),
    HomeFeatureGroup(
        "扩展功能",
        listOf(
            FeatureEntry.SHORTCUTS,
            FeatureEntry.APP_VISIBILITY,
            FeatureEntry.ALL_APPS
        )
    )
)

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
    val context = LocalContext.current
    var accelerateMessage by remember { mutableStateOf("") }
    var requestedCleanupId by remember { mutableStateOf(0L) }

    LaunchedEffect(requestedCleanupId) {
        val targetId = requestedCleanupId
        if (targetId <= 0L) return@LaunchedEffect
        repeat(40) {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.call(
                        ConfigStore.CONFIG_URI, "getCleanupStatus", null, null
                    )
                }.getOrNull()
            }
            if (result != null && result.getLong("requestId", 0L) >= targetId) {
                accelerateMessage = result.getString("message").orEmpty()
                    .ifBlank { "一键清理已执行" }
                return@LaunchedEffect
            }
            delay(500L)
        }
        accelerateMessage = "请求已提交，但 system_server 尚未返回执行结果；请检查 Hook 状态。"
    }

    Scaffold(
        topBar = {
            LargeTopAppBar(
                title = {
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text("Thanox", fontWeight = FontWeight.SemiBold)
                        Text(
                            "系统管理",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = { HomeStatusBadge() }
            )
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 28.dp)
        ) {
            FeatureStatusCard(Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
            Button(
                onClick = {
                    runCatching {
                        val current = ThanoxFeatureConfigStore.load(context)
                        val requestId = maxOf(
                            System.currentTimeMillis(),
                            current.manualCleanupRequestId + 1L
                        )
                        ThanoxFeatureConfigStore.save(
                            context,
                            current.copy(manualCleanupRequestId = requestId)
                        )
                        requestedCleanupId = requestId
                        accelerateMessage = "已提交一键清理，正在等待 system_server 执行…"
                    }.onFailure {
                        accelerateMessage = it.message ?: "清理请求提交失败"
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Image(
                        painter = painterResource(R.drawable.ic_feature_bg_running),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Text("一键加速")
                }
            }
            if (accelerateMessage.isNotBlank()) {
                Text(
                    accelerateMessage,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            homeFeatureGroups.forEach { group ->
                HomeFeatureGroupView(group = group, onSelect = onSelect)
            }
        }
    }
}

@Composable
private fun HomeStatusBadge() {
    val context = LocalContext.current
    var running by remember { mutableStateOf(ConfigStore.isHookActive(context)) }
    LaunchedEffect(Unit) {
        while (true) {
            running = ConfigStore.isHookActive(context)
            delay(2_000L)
        }
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = if (running) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.padding(end = 12.dp)
    ) {
        Text(
            if (running) "已加载" else "未确认",
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            style = MaterialTheme.typography.labelMedium
        )
    }
}

@Composable
private fun FeatureStatusCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var serviceConnected by remember { mutableStateOf(ThanoxRemoteConfig.isConnected()) }
    var serviceCheckFinished by remember { mutableStateOf(ThanoxRemoteConfig.isConnected()) }
    var systemServerHook by remember { mutableStateOf(ConfigStore.isHookActive(context)) }
    var filteredCount by remember { mutableStateOf(ConfigStore.filterCount(context)) }
    var statusMessage by remember { mutableStateOf(ConfigStore.hookStatusMessage(context)) }

    DisposableEffect(Unit) {
        val removeListener = ThanoxRemoteConfig.addConnectionListener { connected ->
            serviceConnected = connected
            if (connected) serviceCheckFinished = true
        }
        onDispose { removeListener() }
    }

    LaunchedEffect(Unit) {
        delay(8_000L)
        serviceCheckFinished = true
    }

    LaunchedEffect(Unit) {
        while (true) {
            systemServerHook = ConfigStore.isHookActive(context)
            filteredCount = ConfigStore.filterCount(context)
            statusMessage = ConfigStore.hookStatusMessage(context)
            delay(2_000L)
        }
    }

    Card(modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Hook 状态（上次初始化结果）", style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f))
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (serviceConnected && systemServerHook)
                        MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.errorContainer
                ) {
                    Text(
                        if (serviceConnected && systemServerHook) "已加载" else "未确认",
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusLine("LSPosed", when {
                    serviceConnected -> "已连接"
                    serviceCheckFinished -> "未连接"
                    else -> "连接中…"
                })
                StatusLine("system_server", if (systemServerHook) "已加载" else "未确认")
            }
            Text("应用列表过滤：$filteredCount 次", style = MaterialTheme.typography.bodySmall)
            if (statusMessage.isNotBlank() &&
                statusMessage != "system_server Hook 安装检查完成"
            ) {
                Text(statusMessage, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun StatusLine(title: String, value: String) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.width(6.dp))
            Text(value, style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun HomeFeatureGroupView(
    group: HomeFeatureGroup,
    onSelect: (FeatureEntry) -> Unit
) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp)
        ) {
            Text(
                group.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                group.entries.forEach { entry ->
                    HomeFeatureTile(entry = entry, onClick = { onSelect(entry) })
                }
            }
        }
    }
}

@Composable
private fun HomeFeatureTile(entry: FeatureEntry, onClick: () -> Unit) {
    var menuExpanded by remember { mutableStateOf(false) }
    val tint = featureTint(entry)
    androidx.compose.foundation.layout.Box(modifier = Modifier.width(72.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth()
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { menuExpanded = true }
                )
                .padding(vertical = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(
                modifier = Modifier.size(58.dp),
                shape = CircleShape,
                color = tint.copy(alpha = 0.20f)
            ) {
                androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
                    Image(
                        painter = painterResource(entry.iconRes),
                        contentDescription = entry.title,
                        modifier = Modifier.size(29.dp),
                        colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(tint)
                    )
                }
            }
            Text(
                entry.title,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
            DropdownMenuItem(
                text = { Text("打开功能") },
                onClick = {
                    menuExpanded = false
                    onClick()
                }
            )
        }
    }
}

private fun featureTint(entry: FeatureEntry): Color = when (entry) {
    FeatureEntry.BACKGROUND_START -> Color(0xFFEF5350)
    FeatureEntry.BACKGROUND_RUNNING -> Color(0xFF42A5F5)
    FeatureEntry.TASK_CLEANUP -> Color(0xFF66BB6A)
    FeatureEntry.PERMISSIONS -> Color(0xFF7E57C2)
    FeatureEntry.SMART_STANDBY -> Color(0xFF26A69A)
    FeatureEntry.WAKE_LOCK -> Color(0xFFFFA726)
    FeatureEntry.SENSORS -> Color(0xFF78909C)
    FeatureEntry.SHORTCUTS -> Color(0xFF8D6E63)
    FeatureEntry.PRIVACY -> Color(0xFFAB47BC)
    FeatureEntry.APP_VISIBILITY -> Color(0xFF5C6BC0)
    FeatureEntry.ALL_APPS -> Color(0xFF78909C)
}

@Composable
private fun FeatureSettingsScreen(entry: FeatureEntry, onBack: () -> Unit) {
    val context = LocalContext.current
    var config by remember { mutableStateOf(ThanoxFeatureConfigStore.load(context)) }
    var apps by remember { mutableStateOf<List<HomeApp>>(emptyList()) }
    var search by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var appFilter by remember { mutableStateOf(AppListFilter.THIRD_PARTY) }
    var sortBy by remember { mutableStateOf(AppSort.NAME) }
    var sortReverse by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var showGlobalSettings by remember { mutableStateOf(false) }
    var selectedApp by remember { mutableStateOf<HomeApp?>(null) }
    var selectedForBatch by remember { mutableStateOf<Set<String>>(emptySet()) }
    var wakeLockObservations by remember { mutableStateOf<List<WakeLockObservation>>(emptyList()) }

    LaunchedEffect(entry) {
        if (entry == FeatureEntry.WAKE_LOCK) {
            while (true) {
                val raw = runCatching {
                    context.contentResolver.call(ConfigStore.CONFIG_URI, "getWakeLockSnapshot", null, null)
                        ?.getString("json")
                }.getOrNull()
                wakeLockObservations = WakeLockObservationCodec.decode(raw)
                delay(1_500L)
            }
        } else {
            wakeLockObservations = emptyList()
        }
    }

    BackHandler(enabled = selectedApp != null || showGlobalSettings) {
        if (selectedApp != null) selectedApp = null else showGlobalSettings = false
    }

    fun persist(next: ThanoxFeatureConfig) {
        runCatching {
            ThanoxFeatureConfigStore.save(context, next)
            config = next
            message = "配置已保存"
        }.onFailure { message = "保存失败：${it.message}" }
    }

    LaunchedEffect(Unit) {
        runCatching { loadHomeApps(context) }
            .onSuccess { apps = it }
            .onFailure { message = "读取应用列表失败：${it.message}" }
    }

    fun packageKey(value: String): String =
        if (':' in value) value else "${apps.firstOrNull { it.packageName == value }?.userId ?: 0}:$value"

    fun packageName(value: String): String = value.substringAfter(':')
    fun packageUserId(value: String): Int = value.substringBefore(':').toIntOrNull() ?: 0

    fun isPackageEnabled(pkg: String): Boolean {
        val key = packageKey(pkg)
        val name = packageName(key)
        return when (entry) {
            FeatureEntry.BACKGROUND_START -> {
                val explicitlyAllowed = key in config.backgroundStartAllowed || name in config.backgroundStartAllowed
                explicitlyAllowed || (key !in config.backgroundStartBlocked && name !in config.backgroundStartBlocked)
            }
            FeatureEntry.BACKGROUND_RUNNING ->
                key in config.backgroundRunningKeep || name in config.backgroundRunningKeep ||
                    (key !in config.backgroundRunningCleanup && name !in config.backgroundRunningCleanup)
            FeatureEntry.TASK_CLEANUP -> key in config.taskCleanupPackages || name in config.taskCleanupPackages
            FeatureEntry.PERMISSIONS -> key in config.appOps || name in config.appOps
            FeatureEntry.SMART_STANDBY -> key in config.smartStandbyPackages || name in config.smartStandbyPackages
            FeatureEntry.WAKE_LOCK -> {
                val userId = packageUserId(key)
                val observed = wakeLockObservations.filter { it.packageName == name && it.userId == userId }
                val rules = config.wakeLockRules[key] ?: config.wakeLockRules[name].orEmpty()
                observed.isNotEmpty() && observed.all { lock ->
                    rules.any { rule ->
                        rule.blocked && (rule.tag == "*" || rule.tag == lock.tag) &&
                            (rule.flags == -1 || rule.flags == lock.flags)
                    }
                }
            }
            FeatureEntry.SENSORS -> key in config.sensorBlockedPackages || name in config.sensorBlockedPackages
            FeatureEntry.SHORTCUTS -> key in config.shortcutPackages || name in config.shortcutPackages
            FeatureEntry.PRIVACY -> key in config.identityProfileByPackage || name in config.identityProfileByPackage
            else -> false
        }
    }

    fun packageEnabledConfig(
        base: ThanoxFeatureConfig,
        pkg: String,
        enabled: Boolean
    ): ThanoxFeatureConfig {
        val key = packageKey(pkg)
        val name = packageName(key)
        val userId = packageUserId(key)
        return when (entry) {
            FeatureEntry.BACKGROUND_START -> base.copy(
                backgroundStartEnabled = true,
                backgroundStartBlocked = if (enabled) base.backgroundStartBlocked - key else base.backgroundStartBlocked + key,
                backgroundStartAllowed = if (enabled) base.backgroundStartAllowed + key else base.backgroundStartAllowed - key
            )
            FeatureEntry.BACKGROUND_RUNNING -> base.copy(
                backgroundRunningEnabled = true,
                backgroundRunningCleanup = if (enabled) base.backgroundRunningCleanup - key else base.backgroundRunningCleanup + key,
                backgroundRunningKeep = if (enabled) base.backgroundRunningKeep else base.backgroundRunningKeep - key
            )
            FeatureEntry.TASK_CLEANUP -> base.copy(
                taskCleanupEnabled = true,
                taskCleanupPackages = if (enabled) base.taskCleanupPackages + key else base.taskCleanupPackages - key
            )
            FeatureEntry.PERMISSIONS -> base.copy(
                appOpsEnabled = true,
                appOps = if (enabled) base.appOps + (key to base.appOps[key].orEmpty()) else base.appOps - key
            )
            FeatureEntry.SMART_STANDBY -> base.copy(
                smartStandbyEnabled = true,
                smartStandbyPackages = if (enabled) base.smartStandbyPackages + key else base.smartStandbyPackages - key
            )
            FeatureEntry.WAKE_LOCK -> {
                val observed = wakeLockObservations.filter { it.packageName == name && it.userId == userId }
                if (observed.isEmpty()) base
                else {
                    val observedKeys = observed.map { it.tag to it.flags }.toSet()
                    val preserved = base.wakeLockRules[key].orEmpty().filterNot { rule ->
                        (rule.tag == "*" && rule.flags == -1) ||
                            observedKeys.any { (tag, flags) -> rule.tag == tag && rule.flags == flags }
                    }
                    val selected = if (enabled) observed.map { lock ->
                        WakeLockRule(lock.tag, lock.flags, true)
                    } else emptyList()
                    val nextRules = preserved + selected
                    base.copy(
                        wakeLockEnabled = true,
                        wakeLockRules = if (nextRules.isEmpty()) base.wakeLockRules - key
                            else base.wakeLockRules + (key to nextRules)
                    )
                }
            }
            FeatureEntry.SENSORS -> base.copy(
                sensorBlockEnabled = true,
                sensorBlockedPackages = if (enabled) base.sensorBlockedPackages + key
                    else base.sensorBlockedPackages - key
            )
            FeatureEntry.SHORTCUTS -> base.copy(
                shortcutCleanerEnabled = true,
                shortcutPackages = if (enabled) base.shortcutPackages + key else base.shortcutPackages - key
            )
            FeatureEntry.PRIVACY -> {
                val profiles = if (base.identityProfiles.any { it.id == "default" }) base.identityProfiles
                    else base.identityProfiles + IdentityProfile("default", "默认隐匿配置", emptyMap())
                base.copy(
                    privacyEnabled = true,
                    identityProfiles = profiles,
                    identityProfileByPackage = if (enabled) base.identityProfileByPackage + (key to "default")
                        else base.identityProfileByPackage - key
                )
            }
            else -> base
        }
    }

    fun requestPackageScope(pkg: String) {
        if (entry == FeatureEntry.PRIVACY || entry == FeatureEntry.SENSORS) {
            val name = packageName(packageKey(pkg))
            ThanoxRemoteConfig.requestScope(name) { _, result -> message = "$name：$result" }
        }
    }

    fun setPackageEnabled(pkg: String, enabled: Boolean) {
        persist(packageEnabledConfig(config, pkg, enabled))
        if (enabled) requestPackageScope(pkg)
    }

    fun setPackagesEnabled(packages: Set<String>, enabled: Boolean) {
        if (packages.isEmpty()) return
        val next = packages.fold(config) { current, pkg ->
            packageEnabledConfig(current, pkg, enabled)
        }
        persist(next)
        if (enabled) packages.forEach(::requestPackageScope)
    }

    if (entry == FeatureEntry.PRIVACY) {
        PrivacySettingsScreen(
            config = config,
            apps = apps,
            onSave = ::persist,
            onBack = onBack
        )
        return
    }

    if (selectedApp != null) {
        AppFeatureDetailScreen(
            entry = entry,
            app = selectedApp!!,
            config = config,
            observedWakeLocks = wakeLockObservations.filter {
                it.packageName == selectedApp!!.packageName &&
                    it.userId == selectedApp!!.userId
            },
            onSave = ::persist,
            onBack = { selectedApp = null }
        )
        return
    }

    if (showGlobalSettings) {
        FeatureGlobalSettingsScreen(entry, config, ::persist, onBack = { showGlobalSettings = false })
        return
    }

    if (entry == FeatureEntry.PERMISSIONS) {
        PermissionOperationsScreen(config = config, onSave = ::persist, onBack = onBack)
        return
    }

    val visibleApps = apps.filter { app ->
        // Keep every installed app visible: an empty observation list must not hide
        // the only place where users can inspect diagnostics or add a manual lock rule.
        val hasObservedWakeLock = true
        val matchesType = when (appFilter) {
            AppListFilter.THIRD_PARTY -> !app.system
            AppListFilter.SYSTEM -> app.system
            AppListFilter.ALL -> true
        }
        hasObservedWakeLock && matchesType &&
            (search.isBlank() || app.label.contains(search, true) || app.packageName.contains(search, true))
    }.let { filtered ->
        val sorted = when (sortBy) {
            AppSort.NAME -> filtered.sortedBy { it.label.lowercase() }
            AppSort.PACKAGE -> filtered.sortedBy { it.packageName.lowercase() }
            AppSort.TYPE -> filtered.sortedBy { it.system }
        }
        if (sortReverse) sorted.reversed() else sorted
    }

    val enabled = when (entry) {
        FeatureEntry.BACKGROUND_START -> config.backgroundStartEnabled
        FeatureEntry.BACKGROUND_RUNNING -> config.backgroundRunningEnabled
        FeatureEntry.TASK_CLEANUP -> config.taskCleanupEnabled
        FeatureEntry.PERMISSIONS -> config.appOpsEnabled
        FeatureEntry.SMART_STANDBY -> config.smartStandbyEnabled
        FeatureEntry.WAKE_LOCK -> config.wakeLockEnabled
        FeatureEntry.SENSORS -> config.sensorBlockEnabled
        FeatureEntry.SHORTCUTS -> config.shortcutCleanerEnabled
        FeatureEntry.PRIVACY -> config.privacyEnabled
        else -> false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(entry.title) },
                navigationIcon = { TextButton(onClick = onBack) { Text("‹") } },
                actions = {
                    TextButton(onClick = { showSearch = !showSearch }) { Text("⌕") }
                    TextButton(onClick = { showGlobalSettings = true }) { Text("⚙") }
                }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FeatureSwitchBar(
                entry = entry,
                checked = enabled,
                onCheckedChange = { value ->
                    val next = when (entry) {
                        FeatureEntry.BACKGROUND_START -> config.copy(backgroundStartEnabled = value)
                        FeatureEntry.BACKGROUND_RUNNING -> config.copy(backgroundRunningEnabled = value)
                        FeatureEntry.TASK_CLEANUP -> config.copy(taskCleanupEnabled = value)
                        FeatureEntry.PERMISSIONS -> config.copy(appOpsEnabled = value)
                        FeatureEntry.SMART_STANDBY -> config.copy(smartStandbyEnabled = value)
                        FeatureEntry.WAKE_LOCK -> config.copy(wakeLockEnabled = value)
                        FeatureEntry.SENSORS -> config.copy(sensorBlockEnabled = value)
                        FeatureEntry.SHORTCUTS -> config.copy(shortcutCleanerEnabled = value)
                        FeatureEntry.PRIVACY -> config.copy(privacyEnabled = value)
                        else -> config
                    }
                    persist(next)
                },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )

            if (showSearch) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    label = { Text("搜索应用名称或包名") },
                    singleLine = true
                )
            }

            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterDropDown(
                    title = "${appFilter.title}（${apps.count { when(appFilter) { AppListFilter.THIRD_PARTY -> !it.system; AppListFilter.SYSTEM -> it.system; AppListFilter.ALL -> true } }}）",
                    options = AppListFilter.entries.map { it.title },
                    onSelected = { value -> appFilter = AppListFilter.entries.first { it.title == value } },
                    modifier = Modifier.weight(1f)
                )
                FilterDropDown(
                    title = "排序：${sortBy.title}${if (sortReverse) " ↓" else ""}",
                    options = AppSort.entries.map { it.title },
                    onSelected = { value -> sortBy = AppSort.entries.first { it.title == value } },
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { sortReverse = !sortReverse }) { Text(if (sortReverse) "↓" else "↑") }
            }

            BatchSelectionBar(
                count = selectedForBatch.size,
                visibleCount = visibleApps.size,
                allVisibleSelected = visibleApps.isNotEmpty() &&
                    visibleApps.all { it.key in selectedForBatch },
                onSelectAll = { checked ->
                    val visiblePackages = visibleApps.map { it.key }.toSet()
                    selectedForBatch = if (checked) selectedForBatch + visiblePackages
                        else selectedForBatch - visiblePackages
                },
                onClear = { selectedForBatch = emptySet() },
                onEnable = {
                    setPackagesEnabled(selectedForBatch, true)
                    selectedForBatch = emptySet()
                },
                onDisable = {
                    setPackagesEnabled(selectedForBatch, false)
                    selectedForBatch = emptySet()
                }
            )

            if (entry == FeatureEntry.WAKE_LOCK && wakeLockObservations.isEmpty()) {
                Text(
                    "没有唤醒锁申请记录。先在应用详情中添加该应用需要管理的标签规则；之后只记录这个应用实际发生的申请，不扫描其他应用，也不追踪系统当前持有的锁。",
                    modifier = Modifier.padding(horizontal = 16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    if (ConfigStore.isHookActive(context)) {
                        "system_server Hook：运行中"
                    } else {
                        "system_server Hook：尚未确认初始化成功"
                    },
                    modifier = Modifier.padding(horizontal = 16.dp),
                    style = MaterialTheme.typography.labelSmall
                )
                ConfigStore.hookStatusMessage(context)
                    .takeIf { it.isNotBlank() && it != "system_server Hook 安装检查完成" }
                    ?.let { message ->
                        Text(
                            message,
                            modifier = Modifier.padding(horizontal = 16.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
            }

            Text(
                "应用列表 · ${visibleApps.size}",
                modifier = Modifier.padding(start = 18.dp, top = 2.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                items(visibleApps, key = { it.key }) { app ->
                    val batchSelected = app.key in selectedForBatch
                    val checked = isPackageEnabled(app.key)
                    FeatureAppListRow(
                        app = app,
                        checked = checked,
                        batchSelected = batchSelected,
                        onClick = {
                            if (selectedForBatch.isNotEmpty()) {
                                selectedForBatch = if (batchSelected) selectedForBatch - app.packageName
                                    else selectedForBatch + app.packageName
                            } else setPackageEnabled(app.key, !checked)
                        },
                        onLongClick = {
                            selectedForBatch = if (batchSelected) selectedForBatch - app.packageName
                                else selectedForBatch + app.packageName
                        },
                        onDetail = { selectedApp = app },
                        status = if (entry == FeatureEntry.WAKE_LOCK) {
                            val locks = wakeLockObservations.filter {
                                it.packageName == app.packageName && it.userId == app.userId
                            }
                            "${locks.size} 种标签 · ${locks.sumOf { it.requestCount }} 次申请 · ${locks.count { it.blocked }} 种最近被拦截"
                        } else featureAppStatus(entry, app, config)
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                }
            }
            if (message.isNotBlank()) {
                Text(message, modifier = Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun FeatureSwitchBar(
    entry: FeatureEntry,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("全局开关", style = MaterialTheme.typography.titleSmall)
                Text(if (checked) "已启用 · ${entry.summary}" else "已关闭 · ${entry.summary}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}

@Composable
private fun FeatureAppListRow(
    app: HomeApp,
    checked: Boolean,
    batchSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDetail: () -> Unit,
    status: String
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth()
            .background(if (batchSelected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = .45f)
                else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            modifier = Modifier.size(40.dp),
            shape = RoundedCornerShape(12.dp),
            color = featureTintForApp(app).copy(alpha = .16f)
        ) {
            androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
                Text(app.label.take(1).uppercase(), style = MaterialTheme.typography.titleMedium,
                    color = featureTintForApp(app))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(app.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(app.packageName, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("用户空间：${app.userId}", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(status, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (batchSelected) Text("已选", style = MaterialTheme.typography.labelSmall)
        else Switch(checked = checked, onCheckedChange = { onClick() })
        androidx.compose.foundation.layout.Box {
            TextButton(onClick = { menuExpanded = true }) { Text("⋮") }
            DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                DropdownMenuItem(text = { Text("详细设置") }, onClick = {
                    menuExpanded = false
                    onDetail()
                })
            }
        }
    }
}

private fun featureTintForApp(app: HomeApp): Color =
    if (app.system) Color(0xFF607D8B) else Color(0xFF4285F4)

@Composable
private fun BatchSelectionBar(
    count: Int,
    visibleCount: Int,
    allVisibleSelected: Boolean,
    onSelectAll: (Boolean) -> Unit,
    onClear: () -> Unit,
    onEnable: () -> Unit,
    onDisable: () -> Unit
) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = allVisibleSelected,
                    onCheckedChange = onSelectAll,
                    enabled = visibleCount > 0
                )
                Text("全选当前列表（$visibleCount）", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Text("已选 $count", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = onClear, enabled = count > 0) { Text("清除") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onEnable, enabled = count > 0) { Text("批量启用") }
                TextButton(onClick = onDisable, enabled = count > 0) { Text("批量停用") }
            }
        }
    }
}

@Composable
private fun FilterDropDown(
    title: String,
    options: List<String>,
    onSelected: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box(modifier) {
        TextButton(onClick = { expanded = true }) { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(option) }, onClick = {
                    expanded = false
                    onSelected(option)
                })
            }
        }
    }
}

private data class PermissionOperationGroup(
    val operation: AppOpItem,
    val apps: List<HomeApp>
)

@Composable
private fun PermissionOperationsScreen(
    config: ThanoxFeatureConfig,
    onSave: (ThanoxFeatureConfig) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var groups by remember { mutableStateOf<List<PermissionOperationGroup>>(emptyList()) }
    var selectedOperation by remember { mutableStateOf<AppOpItem?>(null) }
    var search by remember { mutableStateOf("") }
    var appSearch by remember(selectedOperation?.code) { mutableStateOf("") }
    var selectedForPermission by remember(selectedOperation?.code) { mutableStateOf<Set<String>>(emptySet()) }
    var batchModeExpanded by remember(selectedOperation?.code) { mutableStateOf(false) }
    var permissionAppFilter by remember { mutableStateOf(AppListFilter.THIRD_PARTY) }

    BackHandler(enabled = selectedOperation != null) { selectedOperation = null }

    LaunchedEffect(Unit) {
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val byCode = linkedMapOf<Int, Pair<AppOpItem, MutableList<HomeApp>>>()
                val sourceApps = ConfigStore.installedApps(context).map {
                    HomeApp(it.packageName, it.label, it.system, it.uid, it.userId)
                }.ifEmpty { loadHomeApps(context) }
                sourceApps.forEach { app ->
                    declaredAppOps(context, app.packageName, app.fullUid, app.userId).forEach { operation ->
                        byCode.getOrPut(operation.code) { operation to mutableListOf() }
                            .second.add(app)
                    }
                }
                byCode.values.map { (operation, appList) ->
                    PermissionOperationGroup(
                        operation,
                        appList.distinctBy { it.key }.sortedWith(compareBy({ it.userId }, { it.label.lowercase() }))
                    )
                }.sortedBy { it.operation.name }
            }
        }
        groups = result.getOrDefault(emptyList())
    }

    fun appMatchesFilter(app: HomeApp): Boolean = when (permissionAppFilter) {
        AppListFilter.THIRD_PARTY -> !app.system
        AppListFilter.SYSTEM -> app.system
        AppListFilter.ALL -> true
    }
    val visibleGroups = groups.mapNotNull { group ->
        val filteredApps = group.apps.filter(::appMatchesFilter)
        if (filteredApps.isEmpty() || (search.isNotBlank() &&
                !localizedAppOpName(group.operation).contains(search, true) &&
                !group.operation.name.contains(search, true) &&
                !group.operation.permission.contains(search, true))) null
        else group.copy(apps = filteredApps)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(selectedOperation?.let(::localizedAppOpName) ?: "权限管理")
                },
                navigationIcon = {
                    TextButton(onClick = {
                        if (selectedOperation != null) selectedOperation = null else onBack()
                    }) { Text("‹") }
                }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            FeatureSwitchBar(
                entry = FeatureEntry.PERMISSIONS,
                checked = config.appOpsEnabled,
                onCheckedChange = { onSave(config.copy(appOpsEnabled = it)) },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
            if (selectedOperation == null) {
                FilterDropDown(
                    title = "应用范围：${permissionAppFilter.title}",
                    options = AppListFilter.entries.map { it.title },
                    onSelected = { value -> permissionAppFilter = AppListFilter.entries.first { it.title == value } },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                )
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    label = { Text("搜索权限") },
                    singleLine = true
                )
                LazyColumn(Modifier.weight(1f)) {
                    items(visibleGroups, key = { it.operation.code }) { group ->
                        Row(
                            Modifier.fillMaxWidth().combinedClickable(
                                onClick = { selectedOperation = group.operation },
                                onLongClick = { selectedOperation = group.operation }
                            ).padding(horizontal = 18.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(localizedAppOpName(group.operation), style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "${group.apps.size} 个应用声明此权限",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text("›", style = MaterialTheme.typography.titleLarge)
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f))
                    }
                }
            } else {
                val op = selectedOperation!!
                val appOpsManager = remember { context.getSystemService(AppOpsManager::class.java) }
                val appsForOperation = groups.firstOrNull { it.operation.code == op.code }?.apps.orEmpty()
                val visibleAppsForOperation = appsForOperation.filter(::appMatchesFilter).filter {
                    appSearch.isBlank() || it.label.contains(appSearch, true) ||
                        it.packageName.contains(appSearch, true)
                }
                FilterDropDown(
                    title = "应用范围：${permissionAppFilter.title}",
                    options = AppListFilter.entries.map { it.title },
                    onSelected = { value -> permissionAppFilter = AppListFilter.entries.first { it.title == value } },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                )
                val allVisibleSelected = visibleAppsForOperation.isNotEmpty() &&
                    visibleAppsForOperation.all { it.key in selectedForPermission }

                OutlinedTextField(
                    value = appSearch,
                    onValueChange = { appSearch = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    label = { Text("搜索此权限下的应用") },
                    singleLine = true
                )
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = allVisibleSelected,
                        enabled = visibleAppsForOperation.isNotEmpty(),
                        onCheckedChange = { checked ->
                            val visiblePackages = visibleAppsForOperation.map { it.key }.toSet()
                            selectedForPermission = if (checked) selectedForPermission + visiblePackages
                                else selectedForPermission - visiblePackages
                        }
                    )
                    Text("全选当前列表（${visibleAppsForOperation.size}）", Modifier.weight(1f))
                    Text("已选 ${selectedForPermission.size}", style = MaterialTheme.typography.bodySmall)
                    TextButton(
                        onClick = { selectedForPermission = emptySet() },
                        enabled = selectedForPermission.isNotEmpty()
                    ) { Text("清除") }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    TextButton(
                        onClick = { batchModeExpanded = true },
                        enabled = selectedForPermission.isNotEmpty()
                    ) { Text("批量设置模式") }
                    DropdownMenu(
                        expanded = batchModeExpanded,
                        onDismissRequest = { batchModeExpanded = false }
                    ) {
                        appOpModes.map { it.value to it.label }.forEach { (mode, label) ->
                            DropdownMenuItem(
                                text = { Text(label) },
                                onClick = {
                                    val next = selectedForPermission.fold(config) { current, packageName ->
                                        val rows = current.appOps[packageName].orEmpty()
                                            .filterNot { it.op == op.code } + AppOpRule(op.code, mode)
                                        current.copy(appOpsEnabled = true, appOps = current.appOps + (packageName to rows))
                                    }
                                    onSave(next)
                                    selectedForPermission = emptySet()
                                    batchModeExpanded = false
                                }
                            )
                        }
                    }
                }
                LazyColumn(Modifier.weight(1f)) {
                    items(visibleAppsForOperation, key = { it.key }) { app ->
                        val configured = config.appOps[app.key]
                            ?.firstOrNull { it.op == op.code }?.mode
                        val currentMode = configured ?: runCatching {
                            appOpsManager?.checkOpNoThrow(op.name, app.fullUid, app.packageName) ?: 3
                        }.getOrDefault(3)
                        val modeLabels = appOpModes.map { it.value to it.label }
                        var expanded by remember(app.key, op.code) { mutableStateOf(false) }
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = app.key in selectedForPermission,
                                onCheckedChange = { checked ->
                                    selectedForPermission = if (checked) selectedForPermission + app.key
                                        else selectedForPermission - app.key
                                }
                            )
                            Column(Modifier.weight(1f)) {
                                Text(app.label, style = MaterialTheme.typography.bodyLarge)
                                Text(app.packageName, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("用户空间：${app.userId}", style = MaterialTheme.typography.labelSmall)
                            }
                            androidx.compose.foundation.layout.Box {
                                TextButton(onClick = { expanded = true }) {
                                    Text(modeLabels.firstOrNull { it.first == currentMode }?.second ?: "模式 $currentMode")
                                }
                                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                    modeLabels.forEach { (mode, label) ->
                                        DropdownMenuItem(
                                            text = { Text(label) },
                                            onClick = {
                                                val rows = config.appOps[app.key].orEmpty()
                                                    .filterNot { it.op == op.code } + AppOpRule(op.code, mode)
                                                onSave(config.copy(appOpsEnabled = true, appOps = config.appOps + (app.key to rows)))
                                                expanded = false
                                            }
                                        )
                                    }
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f))
                    }
                }
            }
        }
    }
}

@Composable
private fun FeatureGlobalSettingsScreen(
    entry: FeatureEntry,
    config: ThanoxFeatureConfig,
    onSave: (ThanoxFeatureConfig) -> Unit,
    onBack: () -> Unit
) {
    var ruleCaller by remember(entry) { mutableStateOf("") }
    var ruleTarget by remember(entry) { mutableStateOf("") }
    var ruleAction by remember(entry) { mutableStateOf("DENY") }
    var message by remember(entry) { mutableStateOf("") }
    fun save(next: ThanoxFeatureConfig) = onSave(next)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("${entry.title}设置") },
                navigationIcon = { TextButton(onClick = onBack) { Text("‹") } }
            )
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(entry.summary, style = MaterialTheme.typography.bodySmall)
            when (entry) {
                FeatureEntry.BACKGROUND_START -> {
                    SkipOption("启用后台启动拦截", config.backgroundStartEnabled) {
                        save(config.copy(backgroundStartEnabled = it))
                    }
                    Text("默认允许。应用列表可按目标应用设置拦截或显式放行；下方可建立调用应用 → 目标应用的精确规则。显式目标放行优先，其次按顺序匹配启用的调用规则，最后应用目标拦截名单。")
                    OutlinedTextField(
                        value = ruleCaller,
                        onValueChange = { ruleCaller = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("调用应用包名（支持 *、THIS、SHELL、ROOT）") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = ruleTarget,
                        onValueChange = { ruleTarget = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("目标应用包名（支持 *）") },
                        singleLine = true
                    )
                    FilterDropDown(
                        title = "规则动作：$ruleAction",
                        options = listOf("DENY", "ALLOW"),
                        onSelected = { ruleAction = it },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(onClick = {
                        val caller = ruleCaller.trim()
                        val target = ruleTarget.trim()
                        if (caller.isBlank() || target.isBlank()) {
                            message = "请填写调用应用和目标应用"
                        } else {
                            val rule = "$ruleAction $caller $target"
                            save(config.copy(
                                backgroundStartEnabled = true,
                                backgroundStartRules = config.backgroundStartRules + rule,
                                backgroundStartDisabledRules = config.backgroundStartDisabledRules - rule
                            ))
                            ruleCaller = ""
                            ruleTarget = ""
                            message = "后台启动规则已添加"
                        }
                    }) { Text("添加启动规则") }
                    config.backgroundStartRules.forEach { rule ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(rule, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            Switch(
                                checked = rule !in config.backgroundStartDisabledRules,
                                onCheckedChange = { checked ->
                                    save(config.copy(
                                        backgroundStartDisabledRules = if (checked) config.backgroundStartDisabledRules - rule
                                            else config.backgroundStartDisabledRules + rule
                                    ))
                                }
                            )
                            TextButton(onClick = {
                                save(config.copy(
                                    backgroundStartRules = config.backgroundStartRules - rule,
                                    backgroundStartDisabledRules = config.backgroundStartDisabledRules - rule
                                ))
                            }) { Text("删除") }
                        }
                    }
                }
                FeatureEntry.BACKGROUND_RUNNING -> {
                    SkipOption("启用息屏后台清理", config.backgroundRunningEnabled) {
                        save(config.copy(backgroundRunningEnabled = it))
                    }
                    Text("息屏后延迟：${config.backgroundRunningDelayMs / 1000} 秒")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(10_000L to "10 秒", 30_000L to "30 秒", 60_000L to "60 秒").forEach { (ms, title) ->
                            TextButton(onClick = { save(config.copy(backgroundRunningDelayMs = ms)) }) { Text(title) }
                        }
                    }
                    SkipOption("跳过前台应用", config.skipForeground) { save(config.copy(skipForeground = it)) }
                    SkipOption("跳过音频焦点持有应用", config.skipAudioFocus) { save(config.copy(skipAudioFocus = it)) }
                    SkipOption("跳过有通知的应用", config.skipNotifications) { save(config.copy(skipNotifications = it)) }
                    SkipOption("跳过最近任务中的应用", config.skipRecentTasks) { save(config.copy(skipRecentTasks = it)) }
                    SkipOption("跳过 VPN 应用", config.skipVpn) { save(config.copy(skipVpn = it)) }
                }
                FeatureEntry.TASK_CLEANUP -> {
                    SkipOption("启用任务移除清理", config.taskCleanupEnabled) {
                        save(config.copy(taskCleanupEnabled = it))
                    }
                    SkipOption("跳过有通知的应用", config.taskSkipNotifications) { save(config.copy(taskSkipNotifications = it)) }
                    SkipOption("跳过音频焦点持有应用", config.taskSkipAudioFocus) { save(config.copy(taskSkipAudioFocus = it)) }
                    SkipOption("跳过 VPN 应用", config.taskSkipVpn) { save(config.copy(taskSkipVpn = it)) }
                }
                FeatureEntry.SMART_STANDBY -> {
                    SkipOption("启用乖巧模式", config.smartStandbyEnabled) {
                        save(config.copy(smartStandbyEnabled = it))
                    }
                    Text("由 system_server 统一处理，不需要为应用单独申请作用域。")
                    SkipOption("停止后台服务", config.standbyStopServices) { save(config.copy(standbyStopServices = it)) }
                    SkipOption("解绑应用发起的服务连接", config.standbyUnbindServices) { save(config.copy(standbyUnbindServices = it)) }
                    SkipOption("标记为非活跃", config.standbyMarkInactive) { save(config.copy(standbyMarkInactive = it)) }
                    SkipOption("有通知时跳过", config.standbyBypassNotifications) { save(config.copy(standbyBypassNotifications = it)) }
                    SkipOption("有可见窗口时跳过", config.standbyBypassVisibleWindows) { save(config.copy(standbyBypassVisibleWindows = it)) }
                    SkipOption("阻止后台服务重启", config.standbyBlockServiceRestart) { save(config.copy(standbyBlockServiceRestart = it)) }
                }
                FeatureEntry.PERMISSIONS -> {
                    SkipOption("启用权限管理", config.appOpsEnabled) {
                        save(config.copy(appOpsEnabled = it))
                    }
                    Text("权限模式在应用详情中设置。")
                }
                FeatureEntry.WAKE_LOCK -> {
                    SkipOption("启用唤醒锁拦截", config.wakeLockEnabled) {
                        save(config.copy(wakeLockEnabled = it))
                    }
                    Text("唤醒锁标签规则在应用详情中设置。")
                }
                FeatureEntry.SENSORS -> {
                    SkipOption("启用传感器访问拦截", config.sensorBlockEnabled) {
                        save(config.copy(sensorBlockEnabled = it))
                    }
                    Text("应用详情中选择要阻止的应用。启用应用规则后需授予该应用的 LSPosed 作用域；会隐藏传感器枚举结果，并拒绝普通监听、触发式监听和直接通道配置。")
                }
                FeatureEntry.SHORTCUTS -> {
                    SkipOption("启用快捷方式净化", config.shortcutCleanerEnabled) {
                        save(config.copy(shortcutCleanerEnabled = it))
                    }
                    Text("快捷方式标签与正则规则在应用详情中设置。")
                }
                FeatureEntry.PRIVACY -> {
                    SkipOption("启用隐匿配置", config.privacyEnabled) {
                        save(config.copy(privacyEnabled = it))
                    }
                    Text("设备与 SIM 身份字段在应用详情中设置。")
                }
                else -> Unit
            }
            if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
        }
    }
}

internal fun featureAppStatus(entry: FeatureEntry, app: HomeApp, config: ThanoxFeatureConfig): String {
    val pkg = app.packageName
    val key = app.key
    return when (entry) {
        FeatureEntry.BACKGROUND_START -> when {
            key in config.backgroundStartBlocked -> "已拦截"
            key in config.backgroundStartAllowed -> "显式允许"
            else -> "默认允许"
        }
        FeatureEntry.BACKGROUND_RUNNING -> when {
            key in config.backgroundRunningKeep -> "后台保留"
            key in config.backgroundRunningCleanup -> "息屏清理"
            else -> "允许后台运行"
        }
        FeatureEntry.TASK_CLEANUP -> if (key in config.taskCleanupPackages) "移除任务后清理" else "未加入清理名单"
        FeatureEntry.PERMISSIONS -> "${config.appOps[key]?.size ?: 0} 条权限策略"
        FeatureEntry.SMART_STANDBY -> if (key in config.smartStandbyPackages) "已加入乖巧模式" else "未启用"
        FeatureEntry.WAKE_LOCK -> "${config.wakeLockRules[key]?.size ?: 0} 条唤醒锁规则"
        FeatureEntry.SENSORS -> if (key in config.sensorBlockedPackages) "已阻止传感器访问" else "允许传感器访问"
        FeatureEntry.SHORTCUTS -> if (key in config.shortcutPackages) "已启用快捷方式净化" else "未启用"
        FeatureEntry.PRIVACY -> if (key in config.identityProfileByPackage) "已绑定隐匿配置" else "未绑定配置"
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

private data class AppOpItem(val code: Int, val name: String, val permission: String)

private fun localizedAppOpName(item: AppOpItem): String {
    val permission = item.permission
    val exact = mapOf(
        "android.permission.CAMERA" to "相机",
        "android.permission.RECORD_AUDIO" to "麦克风",
        "android.permission.ACCESS_FINE_LOCATION" to "精确位置信息",
        "android.permission.ACCESS_COARSE_LOCATION" to "大致位置信息",
        "android.permission.ACCESS_BACKGROUND_LOCATION" to "后台位置信息",
        "android.permission.READ_CONTACTS" to "读取联系人",
        "android.permission.WRITE_CONTACTS" to "修改联系人",
        "android.permission.READ_CALL_LOG" to "读取通话记录",
        "android.permission.WRITE_CALL_LOG" to "修改通话记录",
        "android.permission.CALL_PHONE" to "拨打电话",
        "android.permission.READ_PHONE_STATE" to "读取电话状态",
        "android.permission.READ_PHONE_NUMBERS" to "读取本机号码",
        "android.permission.ANSWER_PHONE_CALLS" to "接听电话",
        "android.permission.ADD_VOICEMAIL" to "添加语音邮件",
        "android.permission.USE_SIP" to "使用网络电话",
        "android.permission.SEND_SMS" to "发送短信",
        "android.permission.RECEIVE_SMS" to "接收短信",
        "android.permission.READ_SMS" to "读取短信",
        "android.permission.RECEIVE_MMS" to "接收彩信",
        "android.permission.RECEIVE_WAP_PUSH" to "接收 WAP 推送",
        "android.permission.READ_CALENDAR" to "读取日历",
        "android.permission.WRITE_CALENDAR" to "修改日历",
        "android.permission.BODY_SENSORS" to "身体传感器",
        "android.permission.ACTIVITY_RECOGNITION" to "身体活动",
        "android.permission.READ_EXTERNAL_STORAGE" to "读取存储空间",
        "android.permission.WRITE_EXTERNAL_STORAGE" to "写入存储空间",
        "android.permission.READ_MEDIA_IMAGES" to "读取图片",
        "android.permission.READ_MEDIA_VIDEO" to "读取视频",
        "android.permission.READ_MEDIA_AUDIO" to "读取音频",
        "android.permission.POST_NOTIFICATIONS" to "发送通知",
        "android.permission.BLUETOOTH_SCAN" to "蓝牙扫描",
        "android.permission.BLUETOOTH_CONNECT" to "连接蓝牙设备",
        "android.permission.BLUETOOTH_ADVERTISE" to "蓝牙广播",
        "android.permission.NEARBY_WIFI_DEVICES" to "附近的 Wi-Fi 设备",
        "android.permission.SYSTEM_ALERT_WINDOW" to "显示在其他应用上层",
        "android.permission.WRITE_SETTINGS" to "修改系统设置",
        "android.permission.REQUEST_INSTALL_PACKAGES" to "安装未知应用",
        "android.permission.SCHEDULE_EXACT_ALARM" to "设置精确闹钟",
        "android.permission.USE_EXACT_ALARM" to "使用精确闹钟"
    )
    return exact[permission] ?: item.name.removePrefix("OPSTR_")
        .lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
}

private fun declaredAppOps(
    context: android.content.Context,
    packageName: String,
    uid: Int = android.os.Process.myUid(),
    userId: Int = uid / 100_000
): List<AppOpItem> {
    return runCatching {
        @Suppress("DEPRECATION")
        val packageInfo = if (userId == android.os.Process.myUid() / 100_000) {
            context.packageManager.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
        } else {
            val method = context.packageManager.javaClass.methods.firstOrNull {
                it.name == "getPackageInfoAsUser" && it.parameterTypes.size == 3 &&
                    it.parameterTypes[0] == String::class.java &&
                    it.parameterTypes[1] == Int::class.javaPrimitiveType &&
                    it.parameterTypes[2] == Int::class.javaPrimitiveType
            } ?: error("PackageManager.getPackageInfoAsUser unavailable")
            method.invoke(context.packageManager, packageName, PackageManager.GET_PERMISSIONS, userId)
                as android.content.pm.PackageInfo
        }
        val permissions = packageInfo.requestedPermissions.orEmpty()
        val permissionToOp = AppOpsManager::class.java.getMethod("permissionToOp", String::class.java)
        val strOpToOp = AppOpsManager::class.java.getDeclaredMethod("strOpToOp", String::class.java)
            .apply { isAccessible = true }
        val opToSwitch = AppOpsManager::class.java.getDeclaredMethod("opToSwitch", Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
        permissions.mapNotNull { permission ->
            val opName = permissionToOp.invoke(null, permission) as? String ?: return@mapNotNull null
            val rawCode = (strOpToOp.invoke(null, opName) as? Number)?.toInt() ?: return@mapNotNull null
            val switchCode = (opToSwitch.invoke(null, rawCode) as? Number)?.toInt() ?: rawCode
            AppOpItem(switchCode, opName, permission)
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

private fun loadDeclaredServiceClassNames(
    context: android.content.Context,
    packageName: String,
    userId: Int
): List<String> = runCatching {
    val userContext = if (android.os.Process.myUid() / 100_000 == userId) {
        context
    } else {
        val userHandleClass = Class.forName("android.os.UserHandle")
        val userHandle = userHandleClass.getDeclaredMethod(
            "of", Int::class.javaPrimitiveType
        ).apply { isAccessible = true }.invoke(null, userId)
        android.content.Context::class.java.getDeclaredMethod(
            "createContextAsUser",
            userHandleClass,
            Int::class.javaPrimitiveType
        ).apply { isAccessible = true }.invoke(context, userHandle, 0) as android.content.Context
    }
    @Suppress("DEPRECATION")
    userContext.packageManager.getPackageInfo(
        packageName,
        PackageManager.GET_SERVICES
    ).services.orEmpty()
        .mapNotNull { it.name?.takeIf(String::isNotBlank) }
        .distinct()
        .sorted()
}.getOrDefault(emptyList())

@Composable
private fun AppFeatureDetailScreen(
    entry: FeatureEntry,
    app: HomeApp,
    config: ThanoxFeatureConfig,
    observedWakeLocks: List<WakeLockObservation>,
    onSave: (ThanoxFeatureConfig) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var message by remember(app.key, entry) { mutableStateOf("") }
    var tag by remember(app.key) { mutableStateOf("") }
    var flagsText by remember(app.key) { mutableStateOf("1") }
    var shortcutLabel by remember(app.key) { mutableStateOf("") }
    var shortcutRegex by remember(app.key) { mutableStateOf(false) }
    var identityValues by remember(app.packageName, config.identityProfiles) {
        mutableStateOf(
            config.identityProfiles.firstOrNull { it.id == "default" }?.values.orEmpty().toMutableMap()
        )
    }
    var appOps by remember(app.key) { mutableStateOf<List<AppOpItem>>(emptyList()) }
    var standbyServiceNames by remember(app.key) { mutableStateOf<List<String>>(emptyList()) }
    var scopeMessage by remember(app.key) { mutableStateOf("") }

    LaunchedEffect(app.key, entry) {
        if (entry == FeatureEntry.PERMISSIONS) {
            appOps = declaredAppOps(context, app.packageName, app.fullUid, app.userId)
        }
        if (entry == FeatureEntry.SMART_STANDBY) {
            standbyServiceNames = withContext(Dispatchers.IO) {
                loadDeclaredServiceClassNames(context, app.packageName, app.userId)
            }
        }
    }

    fun update(next: ThanoxFeatureConfig) {
        onSave(next)
    }

    fun toggleSet(current: Set<String>, enabled: Boolean): Set<String> =
        if (enabled) current + app.key else current - app.key

    val appWakeLocks = observedWakeLocks.filter {
        it.packageName == app.packageName && it.userId == app.userId
    }

    fun requestScope() {
        ThanoxRemoteConfig.requestScope(app.packageName) { approved, result ->
            scopeMessage = if (approved) "作用域已授权" else "作用域未授权：$result"
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(app.label)
                        Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                        Text("用户空间：${app.userId}", style = MaterialTheme.typography.labelSmall)
                    }
                },
                navigationIcon = {
                    TextButton(onClick = onBack) { Text("‹") }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp, vertical = 10.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Text(if (app.system) "系统应用" else "第三方应用", style = MaterialTheme.typography.bodySmall)

            when (entry) {
                FeatureEntry.BACKGROUND_START -> {
                    val blocked = app.key in config.backgroundStartBlocked
                    val allowed = app.key in config.backgroundStartAllowed
                    Text("默认策略：允许。此设置只影响该应用作为后台启动目标时的处理。")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("拦截该应用的后台启动", Modifier.weight(1f))
                        Switch(
                            checked = blocked,
                            onCheckedChange = {
                                update(config.copy(
                                    backgroundStartEnabled = true,
                                    backgroundStartBlocked = if (it) config.backgroundStartBlocked + app.key else config.backgroundStartBlocked - app.key,
                                    backgroundStartAllowed = config.backgroundStartAllowed - app.key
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
                                    backgroundStartEnabled = true,
                                    backgroundStartAllowed = if (it) config.backgroundStartAllowed + app.key else config.backgroundStartAllowed - app.key,
                                    backgroundStartBlocked = config.backgroundStartBlocked - app.key
                                ))
                            }
                        )
                    }
                }
                FeatureEntry.BACKGROUND_RUNNING -> {
                    val allowed = app.key in config.backgroundRunningKeep ||
                        app.key !in config.backgroundRunningCleanup
                    val kept = app.key in config.backgroundRunningKeep
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("允许后台运行", Modifier.weight(1f))
                        Switch(allowed, onCheckedChange = { keepAllowed ->
                            update(config.copy(
                                backgroundRunningEnabled = true,
                                backgroundRunningCleanup = if (keepAllowed) {
                                    config.backgroundRunningCleanup - app.key
                                } else {
                                    config.backgroundRunningCleanup + app.key
                                },
                                backgroundRunningKeep = if (keepAllowed) config.backgroundRunningKeep
                                    else config.backgroundRunningKeep - app.key
                            ))
                        })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("加入后台保留名单", Modifier.weight(1f))
                        Switch(kept, onCheckedChange = { keep ->
                            update(config.copy(
                                backgroundRunningEnabled = true,
                                backgroundRunningKeep = if (keep) config.backgroundRunningKeep + app.key
                                    else config.backgroundRunningKeep - app.key,
                                backgroundRunningCleanup = if (keep) config.backgroundRunningCleanup - app.key
                                    else config.backgroundRunningCleanup
                            ))
                        })
                    }
                    Text("默认允许后台运行。加入保留名单会跳过息屏清理和一键清理；加入清理名单的应用会在息屏延迟结束后，按全局跳过条件处理。")
                }
                FeatureEntry.TASK_CLEANUP -> {
                    val selected = app.key in config.taskCleanupPackages
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("从最近任务移除后清理", Modifier.weight(1f))
                        Switch(selected, onCheckedChange = {
                            update(config.copy(taskCleanupEnabled = true, taskCleanupPackages = toggleSet(config.taskCleanupPackages, it)))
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
                            val mode = config.appOps[app.key]?.firstOrNull { it.op == op.code }?.mode ?: 3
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
                                            val rules = config.appOps[app.key].orEmpty()
                                                .filterNot { it.op == op.code } + AppOpRule(op.code, nextMode.value)
                                            update(config.copy(appOpsEnabled = true, appOps = config.appOps + (app.key to rules)))
                                        }) { Text("切换模式") }
                                        TextButton(onClick = {
                                            val rules = config.appOps[app.key].orEmpty().filterNot { it.op == op.code }
                                            val next = if (rules.isEmpty()) config.appOps - app.key else config.appOps + (app.key to rules)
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
                    val selected = app.key in config.smartStandbyPackages
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("加入乖巧模式", Modifier.weight(1f))
                        Switch(selected, onCheckedChange = {
                            update(config.copy(smartStandbyEnabled = true, smartStandbyPackages = toggleSet(config.smartStandbyPackages, it)))
                        })
                    }
                    Text("后台操作由全局选项控制。建议先只启用“标记为非活跃”，再逐项测试停止服务。")
                    Text("服务保留例外", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "勾选的具体服务不会被乖巧模式停止或解绑，也不会被后台服务重启拦截。例外按当前用户空间单独保存。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (standbyServiceNames.isEmpty()) {
                        Text("未读取到该应用在当前用户空间声明的 Service。")
                    } else {
                        standbyServiceNames.forEach { serviceClass ->
                            val exceptionKey = "${app.userId}:${app.packageName}/$serviceClass"
                            val excepted = exceptionKey in config.standbyServiceExceptions
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        serviceClass.removePrefix(app.packageName),
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Text(
                                        "${app.packageName}/$serviceClass",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = excepted,
                                    onCheckedChange = { enabled ->
                                        update(config.copy(
                                            standbyServiceExceptions = if (enabled) {
                                                config.standbyServiceExceptions + exceptionKey
                                            } else {
                                                config.standbyServiceExceptions - exceptionKey
                                            }
                                        ))
                                    }
                                )
                            }
                        }
                    }
                }
                FeatureEntry.WAKE_LOCK -> {
                    val wakeRules = config.wakeLockRules[app.key].orEmpty()
                    Text("按应用规则记录唤醒锁申请（按标签和 flags 分别控制）")
                    if (appWakeLocks.isEmpty()) {
                        Text("该应用尚无申请记录。先添加需要管理的标签规则，之后只记录该应用实际发生的申请。")
                    }
                    appWakeLocks.forEach { lock ->
                        val blocked = wakeRules.any { rule ->
                            rule.blocked && (rule.tag == "*" || rule.tag == lock.tag) &&
                                (rule.flags == -1 || rule.flags == lock.flags)
                        }
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth().padding(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(lock.tag, style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            "flags=0x${lock.flags.toString(16)} · 已申请 ${lock.requestCount} 次",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                        Text(
                                            if (lock.blocked) "最近一次申请已被拦截" else "最近一次申请已放行",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Switch(
                                        checked = blocked,
                                        onCheckedChange = { shouldBlock ->
                                            val observedKeys = appWakeLocks.map { it.tag to it.flags }.toSet()
                                            val preserved = wakeRules.filterNot { rule ->
                                                (rule.tag == "*" && rule.flags == -1) ||
                                                    observedKeys.any { (tag, flags) -> rule.tag == tag && rule.flags == flags }
                                            }
                                            val nextObserved = appWakeLocks.mapNotNull { item ->
                                                val isBlocked = if (item.tag == lock.tag && item.flags == lock.flags) {
                                                    shouldBlock
                                                } else {
                                                    wakeRules.any { rule ->
                                                        rule.blocked && (rule.tag == "*" || rule.tag == item.tag) &&
                                                            (rule.flags == -1 || rule.flags == item.flags)
                                                    }
                                                }
                                                if (isBlocked) WakeLockRule(item.tag, item.flags, true) else null
                                            }
                                            val nextRules = preserved + nextObserved
                                            update(config.copy(
                                                wakeLockEnabled = true,
                                                wakeLockRules = if (nextRules.isEmpty()) config.wakeLockRules - app.key
                                                    else config.wakeLockRules + (app.key to nextRules)
                                            ))
                                        }
                                    )
                                }
                            }
                        }
                    }
                    Text("应用级批量开关会处理上面已观察到的所有标签；单项开关只处理对应标签和 flags。规则只影响后续申请，不会强制释放已经获得的锁。")
                    OutlinedTextField(tag, { tag = it }, Modifier.fillMaxWidth(), label = { Text("唤醒锁标签（* 表示全部）") }, singleLine = true)
                    OutlinedTextField(flagsText, { flagsText = it }, Modifier.fillMaxWidth(), label = { Text("Flags（十进制或 0x 十六进制）" ) }, singleLine = true)
                    Button(onClick = {
                        val flags = parseFlags(flagsText)
                        if (tag.isBlank() || flags == null) message = "请填写有效标签和 flags"
                        else {
                            val rules = config.wakeLockRules[app.key].orEmpty()
                                .filterNot { it.tag == tag.trim() && it.flags == flags } +
                                WakeLockRule(tag.trim(), flags, true)
                            update(config.copy(wakeLockEnabled = true, wakeLockRules = config.wakeLockRules + (app.key to rules)))
                            tag = ""
                            message = "唤醒锁规则已添加"
                        }
                    }) { Text("添加拦截规则") }
                    config.wakeLockRules[app.key].orEmpty().forEach { rule ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(if (rule.tag == "*") "全部唤醒锁" else rule.tag)
                                Text(
                                    if (rule.flags == -1) "全部 flags" else "flags=0x${rule.flags.toString(16)}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            Switch(rule.blocked, onCheckedChange = { blocked ->
                                val rows = config.wakeLockRules[app.key].orEmpty().map {
                                    if (it == rule) it.copy(blocked = blocked) else it
                                }
                                update(config.copy(wakeLockRules = config.wakeLockRules + (app.key to rows)))
                            })
                            TextButton(onClick = {
                                val rows = config.wakeLockRules[app.key].orEmpty() - rule
                                val next = if (rows.isEmpty()) config.wakeLockRules - app.key else config.wakeLockRules + (app.key to rows)
                                update(config.copy(wakeLockRules = next))
                            }) { Text("删除") }
                        }
                    }
                }
                FeatureEntry.SENSORS -> {
                    val selected = app.key in config.sensorBlockedPackages
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("阻止该应用访问传感器", Modifier.weight(1f))
                        Switch(selected, onCheckedChange = { blocked ->
                            update(config.copy(
                                sensorBlockEnabled = true,
                                sensorBlockedPackages = if (blocked) config.sensorBlockedPackages + app.key
                                    else config.sensorBlockedPackages - app.key
                            ))
                            if (blocked) requestScope()
                        })
                    }
                    Text("此功能在目标应用进程内拦截 SensorManager：注册监听和触发式监听返回失败，传感器列表及默认传感器查询返回空。需要授予当前应用对应的 LSPosed 作用域。")
                    if (scopeMessage.isNotBlank()) Text(scopeMessage, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = ::requestScope) { Text("申请 LSPosed 作用域") }
                }
                FeatureEntry.SHORTCUTS -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("启用快捷方式净化", Modifier.weight(1f))
                        Switch(app.key in config.shortcutPackages, onCheckedChange = {
                            update(config.copy(shortcutCleanerEnabled = true, shortcutPackages = toggleSet(config.shortcutPackages, it)))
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
                            val previous = config.shortcutRules.firstOrNull { it.packageName == app.key }
                                ?: ShortcutRule(app.key, emptySet(), emptySet())
                            val nextRule = if (shortcutRegex) previous.copy(labelRegexes = previous.labelRegexes + shortcutLabel.trim())
                                else previous.copy(exactLabels = previous.exactLabels + shortcutLabel.trim())
                            update(config.copy(shortcutCleanerEnabled = true, shortcutRules = config.shortcutRules.filterNot { it.packageName == app.key } + nextRule))
                            shortcutLabel = ""
                            message = "快捷方式规则已添加"
                        }
                    }) { Text("添加标签规则") }
                    val rule = config.shortcutRules.firstOrNull { it.packageName == app.key }
                        ?: ShortcutRule(app.key, emptySet(), emptySet())
                    rule.exactLabels.forEach { label ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(label, Modifier.weight(1f))
                            TextButton(onClick = {
                                val next = rule.copy(exactLabels = rule.exactLabels - label)
                                update(config.copy(shortcutRules = config.shortcutRules.filterNot { it.packageName == app.key } + next))
                            }) { Text("删除") }
                        }
                    }
                    rule.labelRegexes.forEach { pattern ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("正则：$pattern", Modifier.weight(1f))
                            TextButton(onClick = {
                                val next = rule.copy(labelRegexes = rule.labelRegexes - pattern)
                                update(config.copy(shortcutRules = config.shortcutRules.filterNot { it.packageName == app.key } + next))
                            }) { Text("删除") }
                        }
                    }
                }
                FeatureEntry.PRIVACY -> Text("隐匿设置请从功能首页进入。")
                else -> Unit
            }

            if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun PrivacySettingsScreen(
    config: ThanoxFeatureConfig,
    apps: List<HomeApp>,
    onSave: (ThanoxFeatureConfig) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var selectingApps by remember { mutableStateOf(false) }
    var showingRecords by remember { mutableStateOf(false) }
    var privacyRecords by remember { mutableStateOf<List<PrivacyAccessRecord>>(emptyList()) }
    var search by remember { mutableStateOf("") }
    var appFilter by remember { mutableStateOf(AppListFilter.THIRD_PARTY) }
    var selectedProfileId by remember { mutableStateOf(config.identityProfiles.firstOrNull()?.id.orEmpty()) }
    var newProfileName by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var originalValues by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var compareAppKey by remember { mutableStateOf("") }

    val fields = listOf(
        "device_id" to "Device ID（旧版接口）",
        "serial" to "设备序列号",
        "android_id" to "Android ID",
        "line1_number" to "本机号码",
        "sim_serial" to "SIM 卡序列号",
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
    val profile = config.identityProfiles.firstOrNull { it.id == selectedProfileId }
    var profileName by remember(selectedProfileId, config.identityProfiles) {
        mutableStateOf(profile?.label.orEmpty())
    }
    var values by remember(selectedProfileId, config.identityProfiles) {
        mutableStateOf(profile?.values.orEmpty())
    }
    var showN by remember(selectedProfileId, config.identityProfiles) {
        mutableStateOf(profile?.showN ?: false)
    }
    var selectedPackages by remember(selectedProfileId, config.identityProfileByPackage) {
        mutableStateOf(config.identityProfileByPackage.filterValues { it == selectedProfileId }.keys)
    }

    val compareApps = apps.filter { it.key in selectedPackages }
    val compareOptions = compareApps.associateBy {
        "${it.label}（空间 ${it.userId}） · ${it.packageName}"
    }
    val compareApp = compareApps.firstOrNull { it.key == compareAppKey } ?: compareApps.firstOrNull()

    val visibleApps = apps.filter { app ->
        (when (appFilter) {
            AppListFilter.THIRD_PARTY -> !app.system
            AppListFilter.SYSTEM -> app.system
            AppListFilter.ALL -> true
        }) && (search.isBlank() || app.label.contains(search, true) ||
            app.packageName.contains(search, true))
    }

    LaunchedEffect(Unit) {
        while (true) {
            val raw = runCatching {
                context.contentResolver.call(ConfigStore.CONFIG_URI, "getIdentitySnapshot", null, null)
                    ?.getString("json")
            }.getOrNull()
            originalValues = runCatching {
                val json = JSONObject(raw ?: "{}")
                buildMap {
                    val keys = json.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        json.optString(key).takeIf { it.isNotBlank() }?.let { put(key, it) }
                    }
                }
            }.getOrDefault(emptyMap())
            delay(5_000L)
        }
    }

    BackHandler(enabled = true) {
        when {
            showingRecords -> showingRecords = false
            selectingApps -> selectingApps = false
            else -> onBack()
        }
    }

    LaunchedEffect(showingRecords) {
        if (showingRecords) {
            val raw = runCatching {
                context.contentResolver.call(ConfigStore.CONFIG_URI, "getPrivacyCheatRecords", null, null)
                    ?.getString("json")
            }.getOrNull()
            privacyRecords = runCatching {
                val array = org.json.JSONArray(raw ?: "[]")
                buildList {
                    for (index in 0 until array.length()) {
                        val row = array.optJSONObject(index) ?: continue
                        add(
                            PrivacyAccessRecord(
                                packageName = row.optString("packageName"),
                                userId = row.optInt("userId", 0),
                                field = row.optString("field"),
                                timeMills = row.optLong("timeMills", 0L)
                            )
                        )
                    }
                }.asReversed()
            }.getOrDefault(emptyList())
        }
    }

    fun createProfile() {
        val label = newProfileName.trim()
        when {
            label.isEmpty() -> message = "请先输入配置名称"
            config.identityProfiles.any { it.label.equals(label, ignoreCase = true) } ->
                message = "已存在同名配置，请换一个名称"
            else -> {
                val id = "identity_${System.currentTimeMillis()}"
                val next = config.copy(
                    identityProfiles = config.identityProfiles + IdentityProfile(id, label, emptyMap())
                )
                onSave(next)
                selectedProfileId = id
                newProfileName = ""
                message = "身份配置已创建。填写需要伪装的字段，留空则保留本机原始值。"
            }
        }
    }

    fun saveProfile() {
        val current = profile ?: return
        val updated = IdentityProfile(
            id = current.id,
            label = profileName.trim().ifBlank { current.label },
            values = values.filterValues { it.isNotBlank() },
            createAt = current.createAt,
            showN = showN
        )
        val profiles = config.identityProfiles.filterNot { it.id == current.id } + updated
        val mapping = config.identityProfileByPackage.filterValues { it != current.id } +
            selectedPackages.associateWith { current.id }
        onSave(config.copy(
            privacyEnabled = true,
            identityProfiles = profiles,
            identityProfileByPackage = mapping
        ))
        val reloadHint = "首次绑定或刚授予作用域的应用，需要强制停止后重新打开以安装应用级 Hook；已加载 Hook 的应用修改伪装值后会自动刷新。"
        selectedPackages.forEach { pkg ->
            ThanoxRemoteConfig.requestScope(pkg.substringAfter(':')) { approved, result ->
                val scopeResult = result.ifBlank {
                    if (approved) "作用域已授权" else "作用域请求已提交"
                }
                message = "$scopeResult。$reloadHint"
            }
        }
        message = "身份配置已保存；$reloadHint"
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(when { showingRecords -> "隐匿访问记录"; selectingApps -> "选择隐匿应用"; else -> "隐匿身份配置" }) },
                navigationIcon = {
                    TextButton(onClick = {
                        when {
                            showingRecords -> showingRecords = false
                            selectingApps -> selectingApps = false
                            else -> onBack()
                        }
                    }) { Text("‹") }
                }
            )
        }
    ) { padding ->
        if (showingRecords) {
            Column(Modifier.fillMaxSize().padding(padding)) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("${privacyRecords.size} 条记录", Modifier.weight(1f))
                    TextButton(onClick = {
                        context.contentResolver.call(ConfigStore.CONFIG_URI, "clearPrivacyCheatRecords", null, null)
                        privacyRecords = emptyList()
                    }) { Text("清空记录") }
                }
                LazyColumn {
                    items(privacyRecords, key = { "${it.timeMills}:${it.packageName}:${it.field}" }) { record ->
                        val appLabel = apps.firstOrNull {
                            it.packageName == record.packageName && it.userId == record.userId
                        }?.label ?: record.packageName
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Text(appLabel, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "${record.packageName} · 用户空间 ${record.userId}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                "${privacyFieldLabel(record.field)} · ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(record.timeMills))}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        HorizontalDivider()
                    }
                }
            }
        } else if (!selectingApps) {
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("启用隐匿功能", Modifier.weight(1f))
                    Switch(config.privacyEnabled, onCheckedChange = {
                        onSave(config.copy(privacyEnabled = it))
                    })
                }
                Text(
                    "每个身份配置是一套独立的设备/SIM 伪装值。先创建配置，再填写要修改的字段，最后选择应用绑定配置。未填写的字段不修改。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newProfileName,
                        onValueChange = { newProfileName = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("新身份配置名称") },
                        singleLine = true
                    )
                    Button(onClick = ::createProfile) { Text("新建配置") }
                }
                if (config.identityProfiles.isNotEmpty()) {
                    val orderedProfiles = config.identityProfiles.sortedWith(
                        compareByDescending<IdentityProfile> { item ->
                            config.identityProfileByPackage.count { it.value == item.id }
                        }.thenBy { it.label.lowercase() }
                    )
                    val profileOptions = orderedProfiles.associateBy { item ->
                        "${item.label}（绑定 ${config.identityProfileByPackage.count { it.value == item.id }} 个应用）"
                    }
                    FilterDropDown(
                        title = "当前配置：${profile?.label ?: "请选择"}",
                        options = profileOptions.keys.toList(),
                        onSelected = { label ->
                            selectedProfileId = profileOptions[label]?.id.orEmpty()
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (profile == null) {
                    Text("尚无身份配置。输入名称并点击“新建配置”后即可开始配置。")
                } else {
                    OutlinedTextField(
                        value = profileName,
                        onValueChange = { profileName = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("配置名称") },
                        singleLine = true
                    )
                    Text(
                        "创建时间：${if (profile.createAt > 0L) java.text.DateFormat.getDateTimeInstance().format(java.util.Date(profile.createAt)) else "未知"} · 使用应用数：${config.identityProfileByPackage.count { it.value == profile.id }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val boundApps = selectedPackages.map { key ->
                        apps.firstOrNull { it.key == key }?.let { "${it.label}（空间 ${it.userId}）" } ?: key
                    }
                    if (boundApps.isNotEmpty()) {
                        Text("绑定应用：${boundApps.joinToString("、")}", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("显示隐匿访问通知", Modifier.weight(1f))
                        Switch(showN, onCheckedChange = { showN = it })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("需要修改的值", modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium)
                        OutlinedButton(onClick = {
                            values = values.toMutableMap().apply {
                                putAll(IdentityValueGenerator.randomCarrierValues())
                            }
                        }) { Text("随机运营商组合") }
                    }
                    Text(
                        "国家码、MCC/MNC、运营商名称、网络参数和号码按同一国家/运营商成组生成。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    fields.forEach { (key, label) ->
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(label, style = MaterialTheme.typography.labelLarge)
                            OutlinedTextField(
                                value = values[key].orEmpty(),
                                onValueChange = { value ->
                                    values = values.toMutableMap().apply {
                                        if (value.isBlank()) remove(key) else put(key, value)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("伪装值（留空表示不修改）") },
                                singleLine = true,
                                trailingIcon = {
                                    TextButton(onClick = {
                                        values = values.toMutableMap().apply {
                                            if (key in IdentityValueGenerator.carrierFields) {
                                                putAll(IdentityValueGenerator.randomCarrierValues())
                                            } else {
                                                put(key, IdentityValueGenerator.randomValue(key))
                                            }
                                        }
                                    }) {
                                        Text(if (key in IdentityValueGenerator.carrierFields) "随机组合" else "随机")
                                    }
                                }
                            )
                        }
                    }
                    HorizontalDivider()
                    Text("本机实际值（只读）", style = MaterialTheme.typography.titleMedium)
                    if (compareOptions.isNotEmpty()) {
                        FilterDropDown(
                            title = "原始值对照应用：${compareApp?.label ?: "选择应用"}",
                            options = compareOptions.keys.toList(),
                            onSelected = { option -> compareAppKey = compareOptions[option]?.key.orEmpty() },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        Text(
                            "尚未绑定应用，当前显示 system_server 读取到的设备/SIM 原始值。选择应用并启动后，可采集该应用实际读到的原始值。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "设备序列号：${originalValues["serial"] ?: "系统未提供"}",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        CopyValueAction(originalValues["serial"])
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            enabled = originalValues.isNotEmpty(),
                            onClick = {
                                val content = originalValues.toSortedMap().entries.joinToString("\n") { (key, value) ->
                                    "$key=$value"
                                }
                                clipboard.setText(AnnotatedString(content))
                                message = "已复制全部实际参数"
                            }
                        ) { Text("复制全部实际参数") }
                    }
                    val subscriptionIds = originalValues.keys.mapNotNull { key ->
                        Regex("subscription_(\\d+)_slot").matchEntire(key)?.groupValues?.get(1)?.toIntOrNull()
                    }.sorted()
                    if (subscriptionIds.isNotEmpty()) {
                        Text("SIM 卡与网络原始参数", style = MaterialTheme.typography.titleMedium)
                        subscriptionIds.forEach { subId ->
                            val slot = originalValues["subscription_${subId}_slot"]?.toIntOrNull() ?: -1
                            val simOperator = originalValues["subscription_${subId}_sim_operator_name"].orEmpty()
                            val simNumeric = originalValues["subscription_${subId}_sim_operator"].orEmpty()
                            val simCountry = originalValues["subscription_${subId}_sim_country_iso"].orEmpty()
                            val networkOperator = originalValues["subscription_${subId}_network_operator_name"].orEmpty()
                            val networkNumeric = originalValues["subscription_${subId}_network_operator"].orEmpty()
                            val networkCountry = originalValues["subscription_${subId}_network_country_iso"].orEmpty()
                            val simText = "SIM：$simOperator / $simNumeric · $simCountry"
                            val networkText = "网络：$networkOperator / $networkNumeric · $networkCountry"
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("卡槽 ${slot + 1} · Subscription ID $subId", style = MaterialTheme.typography.labelLarge)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(simText, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                    CopyValueAction(simText)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(networkText, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                    CopyValueAction(networkText)
                                }
                            }
                        }
                    }
                    fields.forEach { (key, label) ->
                        val appOriginal = compareApp?.let {
                            originalValues["${it.userId}:${it.packageName}:$key"]
                        }
                        val userOriginal = if (key == "android_id") {
                            compareApp?.let { originalValues["android_id_user_${it.userId}"] }
                        } else null
                        val original = appOriginal ?: userOriginal ?: originalValues[key]
                        val originalSource = when {
                            appOriginal != null -> "目标应用原始值"
                            userOriginal != null -> "用户空间原始值"
                            else -> "system_server 读取值"
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(label, style = MaterialTheme.typography.labelLarge)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SelectionContainer(Modifier.weight(1f)) {
                                    Text(
                                        "$originalSource：${original ?: "暂未读取或系统未提供"}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                CopyValueAction(original)
                            }
                        }
                    }
                    if (originalValues.containsKey("android_id")) {
                        Text(
                            "说明：上方 Android ID 是 system_server 用户上下文读取值。Android 8.0 及以上的 Android ID 还会按应用签名和用户隔离，不能把 system_server 的值误认为每个目标应用的原始值。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text("已绑定应用：${selectedPackages.size} 个")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("通知需要系统授予本应用通知权限", Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = { showingRecords = true }) { Text("访问记录") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = ::saveProfile, modifier = Modifier.weight(1f)) {
                            Text("保存并同步配置")
                        }
                        OutlinedButton(onClick = { selectingApps = true }, modifier = Modifier.weight(1f)) {
                            Text("选择应用")
                        }
                    }
                    TextButton(onClick = {
                        val remaining = config.identityProfiles.filterNot { it.id == profile.id }
                        onSave(config.copy(
                            identityProfiles = remaining,
                            identityProfileByPackage = config.identityProfileByPackage.filterValues { it != profile.id }
                        ))
                        selectedProfileId = remaining.firstOrNull()?.id.orEmpty()
                        message = "身份配置已删除，关联应用已解除绑定"
                    }) { Text("删除当前配置") }
                }
                if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
            }
        } else {
            Column(Modifier.fillMaxSize().padding(padding)) {
                Text(
                    "勾选要使用“${profile?.label ?: "当前身份配置"}”的应用。保存配置后，目标应用还需要在 LSPosed 中启用本模块作用域。",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.bodySmall
                )
                FilterDropDown(
                    title = "应用范围：${appFilter.title}",
                    options = AppListFilter.entries.map { it.title },
                    onSelected = { value -> appFilter = AppListFilter.entries.first { it.title == value } },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                )
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    label = { Text("搜索应用") },
                    singleLine = true
                )
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = visibleApps.isNotEmpty() && visibleApps.all { it.key in selectedPackages },
                        onCheckedChange = { checked ->
                            val visible = visibleApps.map { it.key }.toSet()
                            selectedPackages = if (checked) selectedPackages + visible else selectedPackages - visible
                        }
                    )
                    Text("全选当前列表（${visibleApps.size}）")
                }
                LazyColumn(Modifier.weight(1f)) {
                    items(visibleApps, key = { it.key }) { app ->
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = app.key in selectedPackages,
                                onCheckedChange = { checked ->
                                    selectedPackages = if (checked) selectedPackages + app.key
                                        else selectedPackages - app.key
                                }
                            )
                            Column(Modifier.weight(1f)) {
                                Text(app.label)
                                Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                                Text("用户空间：${app.userId}", style = MaterialTheme.typography.labelSmall)
                                val observedAndroidId = originalValues["${app.userId}:${app.packageName}:android_id"]
                                Text(
                                    if (observedAndroidId != null) "该应用原始 Android ID：$observedAndroidId"
                                    else "尚未采集应用级 Android ID（应用读取后自动记录）",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                Button(
                    onClick = { selectingApps = false },
                    modifier = Modifier.fillMaxWidth().padding(16.dp)
                ) { Text("完成选择（${selectedPackages.size} 个）") }
            }
        }
    }
}

@Composable
private fun CopyValueAction(value: String?) {
    val clipboard = LocalClipboardManager.current
    TextButton(
        enabled = !value.isNullOrBlank(),
        onClick = { value?.takeIf { it.isNotBlank() }?.let { clipboard.setText(AnnotatedString(it)) } }
    ) {
        Text("复制")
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
    var sortBy by remember { mutableStateOf(AppSort.NAME) }
    var showSearch by remember { mutableStateOf(true) }
    var launchMessage by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        runCatching { loadHomeApps(context) }
            .onSuccess { apps = it }
    }

    val visibleApps = apps.filter { app ->
        val matches = when (appFilter) {
            AppListFilter.THIRD_PARTY -> !app.system
            AppListFilter.SYSTEM -> app.system
            AppListFilter.ALL -> true
        }
        matches && (search.isBlank() || app.label.contains(search, true) || app.packageName.contains(search, true))
    }.let { list ->
        when (sortBy) {
            AppSort.NAME -> list.sortedBy { it.label.lowercase() }
            AppSort.PACKAGE -> list.sortedBy { it.packageName.lowercase() }
            AppSort.TYPE -> list.sortedBy { it.system }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("查看全部应用") },
                navigationIcon = { TextButton(onClick = onBack) { Text("‹") } },
                actions = { TextButton(onClick = { showSearch = !showSearch }) { Text("⌕") } }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (showSearch) {
                OutlinedTextField(
                    value = search, onValueChange = { search = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    label = { Text("搜索应用") }, singleLine = true
                )
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterDropDown(
                    title = appFilter.title,
                    options = AppListFilter.entries.map { it.title },
                    onSelected = { value -> appFilter = AppListFilter.entries.first { it.title == value } },
                    modifier = Modifier.weight(1f)
                )
                FilterDropDown(
                    title = "排序：${sortBy.title}",
                    options = AppSort.entries.map { it.title },
                    onSelected = { value -> sortBy = AppSort.entries.first { it.title == value } },
                    modifier = Modifier.weight(1f)
                )
            }
            if (launchMessage.isNotBlank()) {
                Text(launchMessage, modifier = Modifier.padding(horizontal = 16.dp),
                    style = MaterialTheme.typography.bodySmall)
            }
            LazyColumn(Modifier.weight(1f)) {
                items(visibleApps, key = { it.key }) { app ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            Modifier.size(40.dp),
                            shape = RoundedCornerShape(12.dp),
                            color = featureTintForApp(app).copy(alpha = .16f)
                        ) {
                            androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
                                Text(app.label.take(1).uppercase(), color = featureTintForApp(app))
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(app.label, style = MaterialTheme.typography.bodyLarge)
                            Text(app.packageName, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("用户空间：${app.userId}", style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(if (app.system) "系统应用" else "第三方应用",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = {
                            runCatching {
                                val launcherApps = context.getSystemService(android.content.pm.LauncherApps::class.java)
                                    ?: error("LauncherApps unavailable")
                                val user = android.os.UserHandle.getUserHandleForUid(app.fullUid)
                                val activity = launcherApps.getActivityList(app.packageName, user).firstOrNull()
                                    ?: error("该空间没有可启动的 Activity")
                                launcherApps.startMainActivity(activity.componentName, user, null, null)
                            }.onFailure { launchMessage = "启动失败：${it.message}" }
                        }) { Text("启动") }
                        TextButton(onClick = {
                            context.startActivity(
                                Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:${app.packageName}"))
                            )
                        }) { Text("应用信息") }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f))
                }
            }
        }
    }
}
