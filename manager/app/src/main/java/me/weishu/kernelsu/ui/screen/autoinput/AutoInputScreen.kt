package me.weishu.kernelsu.ui.screen.autoinput

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.util.Base64
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.navigation3.LocalNavigator
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 监听（自动输入）。
 *
 * 后台逻辑沿用 auto-input 模块那套脚本：触发判定、脚本喂入、保持运行都由
 * /data/adb/auto_input/bin 下的 shell 负责，App 只做三件事——把脚本落到设备、
 * 读写配置、显示状态。
 *
 *  脚本常驻 : /data/adb/auto_input/bin
 *  开机拉起 : /data/adb/service.d/chen-auto-input.sh（+ late-load.d，兼容越狱模式）
 *  配置目录 : /data/adb/auto_input
 *
 * 所有 root 调用都走 libsu 的一次性 shell（Shell.cmd 每次独立），
 * 避免共享 shell 被卡住的命令堵死导致「进一次页面就丢 root」。
 */
private const val CONF_DIR = "/data/adb/auto_input"
private const val BIN_DIR = "$CONF_DIR/bin"
private const val BOOT_SCRIPT = "/data/adb/service.d/chen-auto-input.sh"
private const val LATE_LOAD_SCRIPT = "/data/adb/late-load.d/chen-auto-input.sh"
private const val BUNDLED_VERSION = "33"

private val SCRIPT_NAMES = listOf(
    "common.sh",
    "daemon.sh",
    "supervisor.sh",
    "keeper.sh",
    "ensure.sh",
    "restart.sh",
    "status.sh",
    "diag.sh",
    "test_input.sh",
    "applist.sh",
)

/** 状态探测：必须绝对轻量，禁止放 dumpsys（单次几秒、输出几 MB，会把 shell 堵死）。 */
private const val STATUS_SCRIPT = """
CONF=/data/adb/auto_input
echo UID=${'$'}(id -u)
[ -d ${'$'}CONF/bin ] && echo DIR=1 || echo DIR=0
{ [ -f /data/adb/service.d/chen-auto-input.sh ] || [ -f /data/adb/late-load.d/chen-auto-input.sh ]; } && echo BOOT=1 || echo BOOT=0
[ -f ${'$'}CONF/DISABLED ] && echo DIS=1 || echo DIS=0
timeout 5 sh ${'$'}CONF/bin/status.sh 2>/dev/null
"""

private const val READ_CONFIG_SCRIPT = """
CONF=/data/adb/auto_input
echo @@PKG
cat ${'$'}CONF/pkg.txt 2>/dev/null
echo
echo @@IN
cat ${'$'}CONF/input.txt 2>/dev/null
echo
echo @@SP
cat ${'$'}CONF/script_path.txt 2>/dev/null
echo
echo @@ASP
cat ${'$'}CONF/app_script_path.txt 2>/dev/null
echo
echo @@SHOW
echo "delay=${'$'}(cat ${'$'}CONF/delay.txt 2>/dev/null)"
echo "speed=${'$'}(cat ${'$'}CONF/speed.txt 2>/dev/null)"
echo "interval=${'$'}(cat ${'$'}CONF/min_interval.txt 2>/dev/null)"
echo "mode=${'$'}(cat ${'$'}CONF/input_mode.txt 2>/dev/null)"
echo "keep=${'$'}(cat ${'$'}CONF/keep_script.txt 2>/dev/null)"
echo "app_on=${'$'}(cat ${'$'}CONF/script_on_app.txt 2>/dev/null)"
"""

private const val TEST_INPUT_SCRIPT = """
if command -v setsid >/dev/null 2>&1; then
    setsid sh /data/adb/auto_input/bin/test_input.sh </dev/null >/dev/null 2>&1 &
else
    nohup sh /data/adb/auto_input/bin/test_input.sh </dev/null >/dev/null 2>&1 &
fi
echo STARTED
"""

private const val REMOVE_SCRIPT = """
CONF=/data/adb/auto_input
for p in ${'$'}(pgrep -f 'auto_input/bin/[s]upervisor\.sh' 2>/dev/null); do kill -9 ${'$'}p 2>/dev/null; done
for p in ${'$'}(pgrep -f 'auto_input/bin/[k]eeper\.sh' 2>/dev/null); do kill -9 ${'$'}p 2>/dev/null; done
for p in ${'$'}(pgrep -f 'auto_input/bin/[d]aemon\.sh' 2>/dev/null); do kill -9 ${'$'}p 2>/dev/null; done
hp=${'$'}(cat ${'$'}CONF/.script_hold_pid 2>/dev/null)
[ -n "${'$'}hp" ] && kill -9 ${'$'}hp 2>/dev/null
cp=${'$'}(cat ${'$'}CONF/.script_child 2>/dev/null)
[ -n "${'$'}cp" ] && kill -9 ${'$'}cp 2>/dev/null
rm -f /data/adb/service.d/chen-auto-input.sh
rm -f /data/adb/late-load.d/chen-auto-input.sh
rm -rf ${'$'}CONF
echo REMOVED
"""

private data class AutoInputStatus(
    val hasRoot: Boolean = true,
    val installed: Boolean = false,
    val bootRegistered: Boolean = false,
    val enabled: Boolean = true,
    val daemonRunning: Boolean = false,
    val supervisorRunning: Boolean = false,
    /** 开机侧常驻看护：在的话 daemon 被杀会被 10 秒内补回来。 */
    val keeperRunning: Boolean = false,
    /** 安全熔断：上次开机动不动就重启时留下的标记，存在时守护不会自启。 */
    val breaker: Boolean = false,
)

private data class AutoInputConfig(
    val pkgs: List<String> = emptyList(),
    val input: String = "",
    val scriptPath: String = "",
    val delaySec: Int = 5,
    val speedSec: Int = 3,
    val minInterval: Int = 8,
    val mode: String = "screen",
    val keepScript: Boolean = true,
    /** 独立开关：进入监听列表里的应用就跑一次脚本（与填内容互不影响）。 */
    val appScriptOn: Boolean = false,
    val appScriptPath: String = "",
)

private data class PmApp(
    val pkg: String,
    val label: String,
    val system: Boolean,
    val launcher: Boolean = false,
)

/** 一次性 root 命令：每次独立 shell，单次卡住不影响后续。 */
private fun sh(script: String): String = runCatching {
    Shell.cmd(script).exec().out.joinToString("\n")
}.getOrDefault("")

private fun loadPmApps(context: Context): List<PmApp> {
    val pm = context.packageManager
    val launcherPkgs = runCatching {
        pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            0,
        ).mapNotNull { it.activityInfo?.packageName }.toSet()
    }.getOrDefault(emptySet())

    // 不做过滤：ROM 把很多日常 app 标成系统应用（realme 上尤其多），
    // 在这里过滤会让列表只剩寥寥几个。是否显示系统应用交给选择器里的开关。
    return pm.getInstalledPackages(0)
        .mapNotNull { info ->
            val ai = info.applicationInfo ?: return@mapNotNull null
            PmApp(
                pkg = info.packageName,
                label = runCatching { ai.loadLabel(pm).toString() }
                    .getOrDefault(info.packageName),
                system = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                launcher = info.packageName in launcherPkgs,
            )
        }
        .filter { it.pkg != "android" && it.pkg != context.packageName }
        .sortedWith(
            compareByDescending<PmApp> { it.launcher }
                .thenBy { it.system }
                .thenBy { it.label.lowercase() },
        )
}

private fun assetBase64(context: Context, name: String): String =
    Base64.encodeToString(
        context.assets.open("autoinput/$name").use { it.readBytes() },
        Base64.NO_WRAP,
    )

/** 写配置：补尾换行（is_target 用 while read 读 pkg.txt，末行缺换行会被丢掉）。 */
private fun writeFile(path: String, content: String): String {
    val body = if (content.endsWith("\n")) content else content + "\n"
    val b64 = Base64.encodeToString(body.toByteArray(), Base64.NO_WRAP)
    return sh("mkdir -p $CONF_DIR\nprintf %s '$b64' | base64 -d > '$path'\necho OK")
}

private fun installScripts(context: Context): String {
    val script = buildString {
        append("mkdir -p $BIN_DIR /data/adb/service.d /data/adb/late-load.d\n")
        SCRIPT_NAMES.forEach { name ->
            append("printf %s '").append(assetBase64(context, "bin/$name"))
                .append("' | base64 -d > $BIN_DIR/$name\n")
            append("chmod 755 $BIN_DIR/$name\n")
        }
        append("rm -f $BIN_DIR/flow_test.sh $BIN_DIR/probe.sh $BIN_DIR/script_probe.sh\n")
        val bootB64 = assetBase64(context, "boot.sh")
        append("printf %s '").append(bootB64)
            .append("' | base64 -d > $BOOT_SCRIPT\n")
        append("chmod 755 $BOOT_SCRIPT\n")
        append("printf %s '").append(bootB64)
            .append("' | base64 -d > $LATE_LOAD_SCRIPT\n")
        append("chmod 755 $LATE_LOAD_SCRIPT\n")
        append("echo '$BUNDLED_VERSION' > $CONF_DIR/.bundled_version\n")
        append("if [ -f $CONF_DIR/DISABLED ] && grep -qE '安全熔断|负载过高|监听把系统拖' $CONF_DIR/DISABLED 2>/dev/null; then rm -f $CONF_DIR/DISABLED; fi\n")
        append("[ -f $CONF_DIR/pkg.txt ] || : > $CONF_DIR/pkg.txt\n")
        append("[ -f $CONF_DIR/input.txt ] || : > $CONF_DIR/input.txt\n")
        append("[ -f $CONF_DIR/script_path.txt ] || : > $CONF_DIR/script_path.txt\n")
        append("[ -f $CONF_DIR/delay.txt ] || echo 5 > $CONF_DIR/delay.txt\n")
        append("[ -f $CONF_DIR/speed.txt ] || echo 3 > $CONF_DIR/speed.txt\n")
        append("[ -f $CONF_DIR/min_interval.txt ] || echo 8 > $CONF_DIR/min_interval.txt\n")
        append("[ -f $CONF_DIR/input_mode.txt ] || echo script > $CONF_DIR/input_mode.txt\n")
        append("if grep -qi '^screen' $CONF_DIR/input_mode.txt 2>/dev/null; then echo script > $CONF_DIR/input_mode.txt; fi\n")
        append("[ -f $CONF_DIR/keep_script.txt ] || echo 1 > $CONF_DIR/keep_script.txt\n")
        append("[ -f $CONF_DIR/order.txt ] || echo script_first > $CONF_DIR/order.txt\n")
        append("[ -f $CONF_DIR/status ] || echo 1 > $CONF_DIR/status\n")
        // 独立脚本触发开关（打开应用时执行），默认关闭，老用户升级后行为不变
        append("[ -f $CONF_DIR/script_on_app.txt ] || echo 0 > $CONF_DIR/script_on_app.txt\n")
        append("[ -f $CONF_DIR/app_script_path.txt ] || : > $CONF_DIR/app_script_path.txt\n")
        // 清掉「软重启后执行脚本」被删后留下的配置，免得设备上一直挂着无效文件
        append("rm -f $CONF_DIR/script_on_softreboot.txt $CONF_DIR/reboot_script_path.txt $CONF_DIR/reboot_script_delay.txt 2>/dev/null\n")
        append("chmod 755 $CONF_DIR 2>/dev/null\n")
        append("[ -s $CONF_DIR/pkg.txt ] && [ -n \"\$(tail -c1 $CONF_DIR/pkg.txt 2>/dev/null)\" ] && echo >> $CONF_DIR/pkg.txt\n")
        append("[ \"\$(cat $CONF_DIR/speed.txt 2>/dev/null | tr -dc '0-9')\" = \"0\" ] && echo 3 > $CONF_DIR/speed.txt\n")
        append("echo INSTALLED\n")
    }
    return sh(script)
}

private fun parseStatus(raw: String): AutoInputStatus = AutoInputStatus(
    hasRoot = raw.lineSequence().any { it.trim() == "UID=0" },
    installed = raw.contains("DIR=1"),
    bootRegistered = raw.contains("BOOT=1"),
    enabled = raw.lineSequence().firstOrNull { it.startsWith("status=") }
        ?.removePrefix("status=")?.trim() != "0",
    daemonRunning = raw.lineSequence().firstOrNull { it.startsWith("daemon=") }
        ?.removePrefix("daemon=")?.trim() == "1",
    supervisorRunning = raw.lineSequence().firstOrNull { it.startsWith("supervisor=") }
        ?.removePrefix("supervisor=")?.trim() == "1",
    keeperRunning = raw.lineSequence().firstOrNull { it.startsWith("keeper=") }
        ?.removePrefix("keeper=")?.trim() == "1",
    breaker = raw.contains("DIS=1"),
)

private fun parseConfig(raw: String): AutoInputConfig {
    val sections = LinkedHashMap<String, StringBuilder>()
    var current = "head"
    sections[current] = StringBuilder()
    raw.lineSequence().forEach { line ->
        if (line.startsWith("@@")) {
            current = line.removePrefix("@@").trim()
            sections[current] = StringBuilder()
        } else {
            sections.getOrPut(current) { StringBuilder() }.append(line).append('\n')
        }
    }
    fun text(key: String): String = sections[key]?.toString()?.trimEnd('\n') ?: ""
    fun num(key: String, fallback: Int): Int =
        sections["SHOW"]?.toString()?.lineSequence()
            ?.firstOrNull { it.startsWith("$key=") }
            ?.removePrefix("$key=")?.trim()?.toIntOrNull() ?: fallback
    fun str(key: String): String =
        sections["SHOW"]?.toString()?.lineSequence()
            ?.firstOrNull { it.startsWith("$key=") }
            ?.removePrefix("$key=")?.trim()?.takeIf { it.isNotEmpty() } ?: ""
    fun flag(key: String): Boolean = str(key) == "1"

    return AutoInputConfig(
        pkgs = text("PKG").lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList(),
        input = text("IN"),
        scriptPath = text("SP").trim(),
        delaySec = num("delay", 5),
        speedSec = num("speed", 3).coerceAtLeast(1),
        minInterval = num("interval", 8),
        mode = str("mode").ifEmpty { "screen" },
        keepScript = true,
        appScriptOn = flag("app_on"),
        appScriptPath = text("ASP").trim(),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutoInputScreen() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val navigator = LocalNavigator.current
    val snackBarHost = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var status by remember { mutableStateOf(AutoInputStatus()) }
    var config by remember { mutableStateOf(AutoInputConfig()) }
    var loaded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var pmApps by remember { mutableStateOf<List<PmApp>>(emptyList()) }

    var showAppPicker by remember { mutableStateOf(false) }
    var showInputEditor by remember { mutableStateOf(false) }
    var showScriptEditor by remember { mutableStateOf(false) }
    var showAppScriptEditor by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    var numberKind by remember { mutableStateOf<NumberKind?>(null) }
    var logText by remember { mutableStateOf("") }
    var confirmRemove by remember { mutableStateOf(false) }
    var lastKeeperFix by remember { mutableStateOf(0L) }

    suspend fun refresh(readConfig: Boolean = true): AutoInputStatus {
        val st = withContext(Dispatchers.IO) { parseStatus(sh(STATUS_SCRIPT)) }
        status = st
        if (readConfig) {
            config = withContext(Dispatchers.IO) { parseConfig(sh(READ_CONFIG_SCRIPT)) }
        }
        loaded = true
        return st
    }

    suspend fun ensureKeeper(st: AutoInputStatus) {
        if (!st.installed || !st.enabled || st.breaker || st.keeperRunning) return
        val now = System.currentTimeMillis()
        if (now - lastKeeperFix < 60_000) return
        lastKeeperFix = now
        withContext(Dispatchers.IO) { sh("sh $BIN_DIR/ensure.sh keeper >/dev/null 2>&1") }
    }

    suspend fun persist(next: AutoInputConfig) {
        busy = true
        withContext(Dispatchers.IO) {
            writeFile("$CONF_DIR/pkg.txt", next.pkgs.joinToString("\n"))
            writeFile("$CONF_DIR/input.txt", next.input)
            writeFile("$CONF_DIR/script_path.txt", next.scriptPath)
            writeFile("$CONF_DIR/delay.txt", next.delaySec.toString())
            writeFile("$CONF_DIR/speed.txt", next.speedSec.coerceAtLeast(1).toString())
            writeFile("$CONF_DIR/min_interval.txt", next.minInterval.toString())
            // 只保留「脚本喂入」；屏幕输入对加固应用没意义，还容易把系统拖死
            writeFile("$CONF_DIR/input_mode.txt", "script")
            writeFile("$CONF_DIR/keep_script.txt", "1")
            writeFile("$CONF_DIR/order.txt", "script_first")
            writeFile("$CONF_DIR/script_on_app.txt", if (next.appScriptOn) "1" else "0")
            writeFile("$CONF_DIR/app_script_path.txt", next.appScriptPath)
        }
        config = next
        busy = false
        snackBarHost.showSnackbar("已保存")
    }

    LaunchedEffect(Unit) {
        var probe = withContext(Dispatchers.IO) { sh(STATUS_SCRIPT) }
        fun probeHasRoot() = probe.lineSequence().any { it.trim() == "UID=0" }
        if (!probeHasRoot()) {
            pmApps = withContext(Dispatchers.IO) { loadPmApps(context) }
            status = AutoInputStatus(hasRoot = false, enabled = false)
            loaded = true
            // 用户去管理器里授权后自动接上，不用退出重进
            while (!probeHasRoot()) {
                delay(5000)
                probe = withContext(Dispatchers.IO) { sh(STATUS_SCRIPT) }
            }
        }
        val version = withContext(Dispatchers.IO) {
            sh("cat $CONF_DIR/.bundled_version 2>/dev/null")
        }.trim()
        val bootOk = withContext(Dispatchers.IO) { sh(STATUS_SCRIPT) }.contains("BOOT=1")
        var upgraded = false
        if (version != BUNDLED_VERSION || !bootOk) {
            busy = true
            withContext(Dispatchers.IO) { installScripts(context) }
            busy = false
            upgraded = true
        }
        refresh()
        ensureKeeper(status)
        pmApps = withContext(Dispatchers.IO) { loadPmApps(context) }
        if (upgraded) {
            // 脚本已覆盖，但常驻进程跑的还是旧代码，交回 keeper 重拉
            withContext(Dispatchers.IO) {
                sh(
                    "for f in keeper supervisor daemon; do " +
                        "p=\$(cat $CONF_DIR/run/\$f.pid 2>/dev/null); " +
                        "[ -n \"\$p\" ] && kill -9 \$p 2>/dev/null; " +
                        "rm -f $CONF_DIR/run/\$f.pid; done; " +
                        "sh $BIN_DIR/ensure.sh >/dev/null 2>&1",
                )
            }
            delay(1200)
            refresh()
        }
        while (true) {
            delay(6000)
            if (busy) continue
            ensureKeeper(refresh(readConfig = false))
        }
    }

    val statusText = when {
        !loaded -> "正在读取状态…"
        busy -> "处理中…"
        !status.hasRoot -> "没有拿到 root"
        !status.installed -> "尚未安装"
        status.breaker -> "安全熔断已暂停"
        !status.enabled -> "已关闭"
        status.daemonRunning -> "监听中"
        !status.keeperRunning -> "正在恢复看护"
        else -> "待命"
    }

    val statusHint = when {
        !loaded -> "正在和守护进程打招呼"
        busy -> "正在写入配置，稍等一下"
        !status.hasRoot -> "去管理器里给 chen 授权，回来会自动接上"
        !status.installed -> "打开开关就会把脚本落到 /data/adb/auto_input"
        status.breaker -> "上次开机动不动重启，守护先停一停"
        !status.enabled -> "已停用，打开开关即可恢复"
        status.daemonRunning -> "切到目标应用，输入框聚焦就会填"
        else -> "守护在待命，切过去就会醒"
    }

    val labelOf: (String) -> String = { pkg ->
        pmApps.firstOrNull { it.pkg == pkg }?.label?.takeIf { it.isNotBlank() } ?: pkg
    }

    val toggle: (Boolean) -> Unit = { on ->
        scope.launch {
            busy = true
            withContext(Dispatchers.IO) {
                if (on) {
                    if (!status.installed) installScripts(context)
                    sh("rm -f ${CONF_DIR}/DISABLED")
                    writeFile("${CONF_DIR}/status", "1")
                    sh("sh ${BIN_DIR}/ensure.sh >/dev/null 2>&1")
                } else {
                    writeFile("${CONF_DIR}/status", "0")
                    sh("sh ${BIN_DIR}/ensure.sh stop >/dev/null 2>&1")
                }
            }
            delay(if (on) 800 else 400)
            refresh()
            busy = false
            snackBarHost.showSnackbar(if (on) "已开启监听" else "已关闭监听")
        }
    }

    val runTest: () -> Unit = {
        scope.launch {
            withContext(Dispatchers.IO) { sh(TEST_INPUT_SCRIPT) }
            snackBarHost.showSnackbar("已触发一次，稍等几秒看目标应用")
        }
    }

    // 开关只写自己那个文件：daemon 每轮实时读，
    // 不需要走全量 persist（那样切一次开关要写十来个文件，体感很钝）。
    val toggleAppScript: (Boolean) -> Unit = { on ->
        scope.launch {
            busy = true
            withContext(Dispatchers.IO) {
                writeFile("$CONF_DIR/script_on_app.txt", if (on) "1" else "0")
            }
            config = config.copy(appScriptOn = on)
            busy = false
            snackBarHost.showSnackbar(if (on) "进入选中的应用就会跑脚本" else "已关闭：进入应用跑脚本")
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackBarHost) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("监听", fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "进入指定应用，自动把内容填进去",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { navigator.pop() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.padding(end = 16.dp).size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 16.dp, end = 16.dp, top = 2.dp, bottom = 28.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            item {
                HeroCard(
                    statusText = statusText,
                    hint = statusHint,
                    running = status.daemonRunning,
                    checked = status.installed && status.enabled && !status.breaker,
                    enabled = loaded && !busy && status.hasRoot,
                    stats = "${config.pkgs.size} 个应用 · 延迟 ${config.delaySec}s · 间隔 ${config.minInterval}s",
                    onCheckedChange = toggle,
                )
            }

            if (loaded && !status.hasRoot) {
                item {
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Outlined.Warning,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "没有拿到 root shell。到管理器里给 chen 授权，本页会自动接上，不用退出。",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }
            }

            item { SectionTitle("监听的应用") }

            if (config.pkgs.isEmpty()) {
                item {
                    EmptyCard(
                        "还没选应用",
                        "选中的应用在前台、输入框聚焦时，会把下面的内容自动填进去。",
                    )
                }
            }

            items(config.pkgs.size) { idx ->
                val pkg = config.pkgs[idx]
                val label = labelOf(pkg)
                RowCard {
                    LetterBadge(label)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            pkg,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = {
                        scope.launch { persist(config.copy(pkgs = config.pkgs - pkg)) }
                    }) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = "移除",
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.06f),
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showAppPicker = true },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp, horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            Icons.Filled.Add,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            "添加应用",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            item { SectionTitle("填入什么") }

            item {
                RowCard(onClick = { showInputEditor = true }) {
                    IconBadge(Icons.Outlined.Edit)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("要填入的内容", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(
                            if (config.input.isBlank()) "还没填，点这里输入"
                            else config.input.lineSequence().count { it.isNotBlank() }.let { "$it 行内容" },
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ChevronRight()
                }
            }

            item {
                RowCard(onClick = { showScriptEditor = true }) {
                    IconBadge(Icons.Outlined.Code)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("脚本路径", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(
                            config.scriptPath.ifBlank { "没指定，就只填文字" },
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    ChevronRight()
                }
            }

            item {
                RowCard(onClick = { runTest() }) {
                    IconBadge(Icons.Outlined.PlayArrow)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("立即跑一次", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text("不用等切应用，直接验证脚本和填入", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    ChevronRight()
                }
            }

            item { SectionTitle("节奏") }

            item {
                ParamRow("切过去后等", "${config.delaySec} 秒") { numberKind = NumberKind.Delay }
            }
            item {
                ParamRow("每条之间停", "${config.speedSec} 秒") { numberKind = NumberKind.Speed }
            }
            item {
                ParamRow("两次执行最少隔", "${config.minInterval} 秒") { numberKind = NumberKind.Interval }
            }

            item { SectionTitle("维护") }

            item {
                RowCard(onClick = {
                    scope.launch {
                        busy = true
                        withContext(Dispatchers.IO) { sh("sh $BIN_DIR/ensure.sh >/dev/null 2>&1") }
                        delay(2000)
                        refresh()
                        busy = false
                        snackBarHost.showSnackbar("已重启监听")
                    }
                }) {
                    IconBadge(Icons.Outlined.Refresh)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("重启守护", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text("配置改了没生效时点一下", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    ChevronRight()
                }
            }

            item {
                RowCard(onClick = {
                    scope.launch {
                        logText = withContext(Dispatchers.IO) { sh("sh $BIN_DIR/diag.sh 2>&1") }
                        showLog = true
                    }
                }) {
                    IconBadge(Icons.Outlined.Build)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("诊断信息", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text("看脚本、进程、配置有没有问题", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    ChevronRight()
                }
            }

            item {
                RowCard(onClick = { confirmRemove = true }) {
                    IconBadge(Icons.Outlined.Delete, tint = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "移除监听",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Text("清掉脚本、开机脚本和全部配置", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }

    if (showAppPicker) {
        AppPickerDialog(
            apps = pmApps,
            selected = config.pkgs,
            onDismiss = { showAppPicker = false },
            onConfirm = { picked ->
                showAppPicker = false
                scope.launch { persist(config.copy(pkgs = picked)) }
            },
        )
    }

    if (showInputEditor) {
        TextEditorDialog(
            title = "要填入的内容",
            initial = config.input,
            allowEmpty = true,
            onDismiss = { showInputEditor = false },
            onConfirm = { text ->
                showInputEditor = false
                scope.launch { persist(config.copy(input = text)) }
            },
        )
    }

    if (showScriptEditor) {
        TextEditorDialog(
            title = "脚本路径",
            initial = config.scriptPath,
            allowEmpty = true,
            singleLine = true,
            onDismiss = { showScriptEditor = false },
            onConfirm = { text ->
                showScriptEditor = false
                scope.launch { persist(config.copy(scriptPath = text.trim())) }
            },
        )
    }

    if (showAppScriptEditor) {
        TextEditorDialog(
            title = "打开应用时执行的脚本",
            initial = config.appScriptPath,
            allowEmpty = true,
            singleLine = true,
            onDismiss = { showAppScriptEditor = false },
            onConfirm = { text ->
                showAppScriptEditor = false
                val path = text.trim()
                scope.launch {
                    persist(
                        config.copy(
                            appScriptPath = path,
                            // 刚设完路径就直接生效，省得用户再回头点一次开关
                            appScriptOn = path.isNotEmpty(),
                        ),
                    )
                }
            },
        )
    }

    numberKind?.let { kind ->
        val (title, current, min, max) = when (kind) {
            NumberKind.Delay -> Quad("切过去后等几秒", config.delaySec, 0, 120)
            NumberKind.Speed -> Quad("每条之间停几秒", config.speedSec, 1, 120)
            NumberKind.Interval -> Quad("两次执行最少隔几秒", config.minInterval, 1, 3600)
        }
        NumberDialog(
            title = title,
            initial = current,
            min = min,
            max = max,
            onDismiss = { numberKind = null },
            onConfirm = { value ->
                numberKind = null
                scope.launch {
                    persist(
                        when (kind) {
                            NumberKind.Delay -> config.copy(delaySec = value)
                            NumberKind.Speed -> config.copy(speedSec = value.coerceAtLeast(1))
                            NumberKind.Interval -> config.copy(minInterval = value)
                        },
                    )
                }
            },
        )
    }

    if (showLog) {
        AlertDialog(
            onDismissRequest = { showLog = false },
            title = { Text("诊断信息") },
            text = {
                Column(modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text(logText, fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = { showLog = false }) { Text("关闭") }
            },
        )
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("移除监听") },
            text = { Text("会杀掉守护进程并删掉 /data/adb/auto_input 与开机脚本，配置一起清空。确定？") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    scope.launch {
                        busy = true
                        withContext(Dispatchers.IO) { sh(REMOVE_SCRIPT) }
                        delay(600)
                        refresh()
                        busy = false
                        snackBarHost.showSnackbar("已移除")
                    }
                }) { Text("移除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("取消") } },
        )
    }
}

private data class Quad(val title: String, val value: Int, val min: Int, val max: Int)

private enum class NumberKind { Delay, Speed, Interval }

/** 主卡：黑底白猫，跟桌面图标一套配色。 */
@Composable
private fun HeroCard(
    statusText: String,
    hint: String,
    running: Boolean,
    checked: Boolean,
    enabled: Boolean,
    stats: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = CatInk),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.07f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    // 用桌面图标那张照片（本源图满幅，无透明边），方形圆角与图标本身一致；
                    // 照片本身偏黑，加一圈极淡白描边把边和墨色卡片分开。
                    painter = painterResource(R.drawable.ic_launcher_photo),
                    contentDescription = null,
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(15.dp))
                        .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(15.dp)),
                    contentScale = ContentScale.Crop,
                )
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // 运行态套一圈同色淡光，静态时只留小点
                        Box(
                            modifier = Modifier
                                .size(15.dp)
                                .clip(CircleShape)
                                .background(if (running) CatLive.copy(alpha = 0.18f) else Color.Transparent),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (running) CatLive else CatIdle),
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Text(
                            statusText,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(5.dp))
                    Text(hint, fontSize = 11.sp, color = CatDim, lineHeight = 15.sp)
                }
                Switch(
                    checked = checked,
                    onCheckedChange = onCheckedChange,
                    enabled = enabled,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = CatInk,
                        checkedTrackColor = Color(0xFFEDEDF2),
                        uncheckedThumbColor = Color(0xFF8C8C95),
                        uncheckedTrackColor = Color(0x33FFFFFF),
                        uncheckedBorderColor = Color(0x66FFFFFF),
                        disabledCheckedThumbColor = CatInk.copy(alpha = 0.4f),
                        disabledCheckedTrackColor = Color(0xFFEDEDF2).copy(alpha = 0.4f),
                        disabledUncheckedThumbColor = Color(0xFF8C8C95).copy(alpha = 0.35f),
                        disabledUncheckedTrackColor = Color(0x1FFFFFFF),
                        disabledUncheckedBorderColor = Color(0x33FFFFFF),
                    ),
                )
            }
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                ) {
                    Text(stats, fontSize = 10.sp, color = CatDim)
                }
                Spacer(Modifier.weight(1f))
                AccentBars()
            }
        }
    }
}

private val CatInk = Color(0xFF0A0B0E)
private val CatDim = Color(0xFF9AA0AC)
private val CatLive = Color(0xFF8FB8FF)
private val CatIdle = Color(0xFF5A6070)

/** 右下角三根渐隐竖条：跟新图标的冷光边缘一个调子。 */
@Composable
private fun AccentBars() {
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Box(Modifier.width(2.dp).height(6.dp).clip(RoundedCornerShape(1.dp)).background(CatDim.copy(alpha = 0.35f)))
        Box(Modifier.width(2.dp).height(10.dp).clip(RoundedCornerShape(1.dp)).background(CatLive.copy(alpha = 0.85f)))
        Box(Modifier.width(2.dp).height(7.dp).clip(RoundedCornerShape(1.dp)).background(CatDim.copy(alpha = 0.5f)))
    }
}

@Composable
private fun SectionTitle(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 16.dp, bottom = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.6.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .weight(1f)
                .height(1.dp)
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0f),
                        ),
                    ),
                ),
        )
    }
}

@Composable
private fun RowCard(
    onClick: (() -> Unit)? = null,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

/** 带独立开关的行：整行点开是设脚本路径，右边开关单独控制启停。 */
@Composable
private fun TriggerRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onClick: () -> Unit,
) {
    RowCard(onClick = onClick) {
        IconBadge(icon)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(
                subtitle,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@Composable
private fun IconBadge(
    icon: ImageVector,
    tint: Color = MaterialTheme.colorScheme.primary,
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(tint.copy(alpha = 0.13f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(17.dp), tint = tint)
    }
}

/** 应用首字母圆片，比加载 icon 更轻。 */
@Composable
private fun LetterBadge(label: String) {
    val ch = label.trim().firstOrNull()?.uppercase() ?: "?"
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            ch,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}

@Composable
private fun ChevronRight() {
    Icon(
        Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = null,
        modifier = Modifier.size(18.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
    )
}

@Composable
private fun EmptyCard(title: String, body: String) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            Text(body, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 17.sp)
        }
    }
}

@Composable
private fun ParamRow(title: String, value: String, onClick: () -> Unit) {
    RowCard(onClick = onClick) {
        Text(title, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(9.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Text(
                value,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(Modifier.width(2.dp))
        ChevronRight()
    }
}

@Composable
private fun AppPickerDialog(
    apps: List<PmApp>,
    selected: List<String>,
    onDismiss: () -> Unit,
    onConfirm: (List<String>) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf(selected.toSet()) }
    // 默认只列「有桌面图标的 + 用户自己装的」；ROM 把常用 app 判成系统应用时，
    // 勾上这个开关就能看到全部包。
    var showSystem by remember { mutableStateOf(false) }
    val base = remember(apps, showSystem) {
        if (showSystem) apps else apps.filter { it.launcher || !it.system }
    }
    val systemCount = remember(apps) { apps.count { it.system } }
    val filtered = remember(query, base) {
        if (query.isBlank()) base
        else base.filter {
            it.label.contains(query, ignoreCase = true) || it.pkg.contains(query, ignoreCase = true)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选监听应用") },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("搜索（${filtered.size}）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showSystem = !showSystem }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.Checkbox(
                        checked = showSystem,
                        onCheckedChange = { showSystem = it },
                    )
                    Text(
                        "显示系统应用（$systemCount）",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(4.dp))
                LazyColumn(modifier = Modifier.heightIn(max = 380.dp)) {
                    items(filtered.size) { i ->
                        val app = filtered[i]
                        val on = app.pkg in draft
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    draft = if (on) draft - app.pkg else draft + app.pkg
                                }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.Checkbox(checked = on, onCheckedChange = {
                                draft = if (it) draft + app.pkg else draft - app.pkg
                            })
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(app.label, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (app.system) "${app.pkg} · 系统" else app.pkg,
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(apps.map { it.pkg }.filter { it in draft }) }) {
                Text("保存")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun TextEditorDialog(
    title: String,
    initial: String,
    allowEmpty: Boolean,
    singleLine: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = if (singleLine) 56.dp else 180.dp),
                singleLine = singleLine,
                textStyle = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(text) },
                enabled = allowEmpty || text.isNotBlank(),
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun NumberDialog(
    title: String,
    initial: Int,
    min: Int,
    max: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var text by remember { mutableStateOf(initial.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { v -> text = v.filter { it.isDigit() }.take(6) },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                ),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = {
                val v = text.toIntOrNull()?.coerceIn(min, max) ?: initial
                onConfirm(v)
            }) { Text("确定") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
