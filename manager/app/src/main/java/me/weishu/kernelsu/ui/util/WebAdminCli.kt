package me.weishu.kernelsu.ui.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import me.weishu.kernelsu.ksuApp
import java.io.File

/**
 * 网页管理器 CLI 封装（服务本体跑在 ksud 里，不依赖 App）。
 *
 * 开关、取地址、重启、重置密钥都走 `libksud.so webadmin <args>`。
 */
object WebAdminCli {

    private const val TAG = "ChenWebAdmin"

    /** 把输出里可能出现的访问密钥打码（日志里绝不落原文）。 */
    private fun redact(s: String): String =
        s.replace(Regex("(/x7k9f/)[0-9a-fA-F]{16,}"), "$1<已隐藏>")

    private fun daemonPath(): String =
        ksuApp.applicationInfo.nativeLibraryDir + File.separator + "libksud.so"

    private fun run(args: String): String = runCatching {
        val out = ArrayList<String>()
        val err = ArrayList<String>()
        val result = getRootShell().newJob()
            .add("${daemonPath()} webadmin $args")
            .to(out, err)
            .exec()
        if (result.code != 0) {
            Log.w(TAG, "ksud webadmin $args 退出码 ${result.code}: ${redact(err.joinToString("\n"))}")
            return@runCatching ""
        }
        out.joinToString("\n").trim()
    }.getOrElse {
        Log.w(TAG, "ksud webadmin $args 执行失败", it)
        ""
    }

    /** 开关（打开会顺手把 ksud 常驻进程拉起来） */
    fun setEnabled(enable: Boolean): Boolean {
        val out = run(if (enable) "on" else "off")
        Log.i(TAG, "webadmin ${if (enable) "on" else "off"} → ${redact(out)}")
        return out.isNotEmpty()
    }

    /** 访问地址（含专属访问密钥）；失败返回空串 */
    fun url(): String {
        val out = run("url")
        return if (out.startsWith("http://")) out else ""
    }

    fun status(): String = run("status")

    fun isEnabled(): Boolean = status().lineSequence()
        .any { it.trim().startsWith("enabled=1") }

    /** 确保在跑且跑的是当前这份 ksud（一样就什么都不做） */
    fun sync(): Boolean {
        val out = run("sync")
        Log.i(TAG, "webadmin sync → ${redact(out)}")
        return out.isNotEmpty()
    }

    /** 重启常驻进程（先停再起） */
    fun restart(): Boolean {
        val out = run("restart")
        Log.i(TAG, "webadmin restart → ${redact(out)}")
        return out.isNotEmpty()
    }

    /** 重置访问密钥，返回新的完整地址（失败返回空串） */
    fun resetToken(): String {
        val out = run("reset-token")
        return out.lineSequence().map { it.trim() }.lastOrNull { it.startsWith("http://") } ?: ""
    }

    /** 复制完整地址到剪贴板 */
    fun copyUrl(context: Context, url: String): Boolean = runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("chen 网页管理器", url))
        true
    }.getOrDefault(false)

    /** 用本机浏览器打开；成功返回 null，失败返回错误描述 */
    fun openInBrowser(context: Context, url: String): String? {
        if (url.isBlank()) return "地址还没读到（ksud 没起来？）"
        return runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            null
        }.getOrElse { it.message ?: it.javaClass.simpleName }
    }
}
