package me.weishu.kernelsu.ui.gate

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.telecom.TelecomManager
import android.widget.Toast
import androidx.annotation.RequiresApi
import com.topjohnwu.superuser.ShellUtils
import me.weishu.kernelsu.Natives
import me.weishu.kernelsu.ui.MainActivity
import me.weishu.kernelsu.ui.util.getRootShell

/**
 * 隐身模式退出口：拨号盘输入 `*#*#<密令>#*#*`（默认 70707，网页管理器里可改）。
 *
 * 收到密令后关闭内核隐身开关（GET_INFO 重新上报 MANAGER 标志），
 * 界面立刻恢复正常，并拉起 [MainActivity]。
 *
 * 密令与网页管理器写的是同一个文件 `/data/adb/ksu/stealth_code`（root 600，用 root shell 读取）；
 * 文件不存在时用默认 70707。网页管理器本身不受隐身影响，就算拨号退不出来也能回网页关掉。
 */
class StealthReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SECRET_CODE) return
        if (!senderTrusted(context)) return

        // 清单里只声明了 scheme（不写 host），所有密令都会送到这里，由代码比对
        val dialed = intent.data?.host ?: return

        val pending = goAsync()
        Thread {
            try {
                val kernelState = runCatching { Natives.stealthState() }.getOrDefault(-1)
                val accepted = acceptedCodes()
                if (dialed !in accepted) {
                    // 密令内容不写日志
                    android.util.Log.w(TAG, "密令不匹配，已忽略")
                    return@Thread
                }

                val wasEnabled = kernelState == 1
                val restored = if (wasEnabled) {
                    runCatching { Natives.stealthSet(false) }.getOrDefault(false)
                } else {
                    false
                }
                android.util.Log.i(TAG, "恢复完成: kernelState=$kernelState restored=$restored")

                Handler(Looper.getMainLooper()).post {
                    try {
                        when {
                            kernelState == 0 ->
                                Toast.makeText(context, "隐身模式未开启", Toast.LENGTH_SHORT).show()

                            restored -> {
                                Toast.makeText(context, "已关闭隐身模式", Toast.LENGTH_SHORT).show()
                                val launch = Intent(context, MainActivity::class.java).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                                }
                                context.startActivity(launch)
                            }

                            else -> Toast.makeText(
                                context,
                                "关闭隐身失败（内核不支持或管理器未认主）",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    } catch (t: Throwable) {
                        android.util.Log.w(TAG, "密令收尾异常", t)
                    } finally {
                        runCatching { pending.finish() }
                    }
                }
            } catch (t: Throwable) {
                android.util.Log.w(TAG, "密令处理异常", t)
                runCatching { pending.finish() }
            }
        }.start()
    }

    /** 磁盘上的密令；没有文件（或读不到）时退回默认 70707 */
    private fun acceptedCodes(): Set<String> {
        val disk = runCatching {
            ShellUtils.fastCmd(getRootShell(), "cat $CODE_PATH 2>/dev/null")
                .trim()
                .filter { it.isDigit() }
                .take(12)
        }.getOrNull()
        return if (disk.isNullOrBlank()) setOf(DEFAULT_CODE) else setOf(disk)
    }

    /** 只放行拨号盘那一路发来的密令（API 34+ 才拿得到发送方；更老的系统退回旧行为） */
    private fun senderTrusted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true

        val uid = runCatching { sentFromUidCompat() }.getOrDefault(-1)
        if (uid < 0) return true
        if (uid == Process.SYSTEM_UID || uid == Process.PHONE_UID || uid == Process.myUid()) return true

        val pkgs = LinkedHashSet<String>()
        runCatching { sentFromPackageCompat() }.getOrNull()
            ?.takeIf { it.isNotBlank() }?.let { pkgs.add(it) }
        runCatching { context.packageManager.getPackagesForUid(uid) }
            .getOrNull()?.forEach { pkgs.add(it) }
        if (pkgs.isEmpty()) return false

        val dialer = runCatching {
            context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage
        }.getOrNull()
        if (dialer != null && pkgs.contains(dialer)) return true

        return pkgs.any { pkg ->
            runCatching {
                val ai = context.packageManager.getApplicationInfo(pkg, 0)
                (ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
            }.getOrDefault(false)
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun sentFromUidCompat(): Int = sentFromUid

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun sentFromPackageCompat(): String? = sentFromPackage

    companion object {
        private const val TAG = "chen-stealth"
        private const val ACTION_SECRET_CODE = "android.provider.Telephony.SECRET_CODE"
        private const val CODE_PATH = "/data/adb/ksu/stealth_code"
        private const val DEFAULT_CODE = "70707"
    }
}
