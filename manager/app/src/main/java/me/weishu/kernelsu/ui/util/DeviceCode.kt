package me.weishu.kernelsu.ui.util

import android.content.Context
import android.media.MediaDrm
import android.os.Build
import android.util.Base64
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * 设备码（一机一卡）：绑定手机自带的系统级硬件指纹，而不是随应用签名变化的 ANDROID_ID。
 *
 * Android 8+ 的 ANDROID_ID 按「签名证书 + 包名 + 用户」隔离：换签名重新打包后值会变，
 * 服务端就会把同一台手机识别成新设备并提示「卡密已绑定其他设备」。这里改为读取
 * 与签名/包名无关的硬件与系统属性，按以下优先级取第一个可用来源：
 *   1) 硬件序列号（ro.serialno / ro.boot.serialno / ro.serial）
 *   2) Widevine 设备唯一 ID（MediaDrm，系统级、跨应用一致）
 *   3) 上述都拿不到时退回主板/品牌/机型等稳定 Build 属性
 * 只拼不会随 OTA / 重装 / 换签名变化的字段，不拼 Build.FINGERPRINT / DISPLAY / ID。
 *
 * 输出保持 6 字节 SHA-256 的 XXXX-XXXX-XXXX 格式（sbkey 服务端只做等值比对，不校验算法）。
 */
object DeviceCode {
    private const val SALT = "sb-manager-v1"
    private const val UNKNOWN = "unknown"
    private const val FALLBACK = "0000-0000-0000"

    @Volatile
    private var cached: String? = null

    @JvmStatic
    @Synchronized
    fun get(context: Context): String {
        cached?.let { return it }
        val code = try {
            compute()
        } catch (t: Throwable) {
            FALLBACK
        }
        cached = code
        return code
    }

    private fun compute(): String {
        val serial = firstValid(
            sysProp("ro.serialno"),
            sysProp("ro.boot.serialno"),
            sysProp("ro.serial")
        )
        if (serial != null) return hash("serial|$serial")

        val widevine = widevineId()
        if (widevine != null) return hash("widevine|$widevine")

        val props = buildProps()
        if (props.isNotEmpty()) return hash("build|" + props.joinToString("|"))

        return FALLBACK
    }

    private fun firstValid(vararg values: String?): String? =
        values.firstOrNull { isValidId(it) }

    private fun isValidId(value: String?): Boolean {
        val s = value?.trim()?.lowercase(Locale.US) ?: return false
        return s.isNotEmpty() && s != UNKNOWN && s != "null" && s != "none" && s != "0" &&
                s != "000000000000000"
    }

    /** 读取系统属性；高版本 Android 可能限制反射，失败返回 null 由下一来源兜底 */
    private fun sysProp(key: String): String? {
        return try {
            val cls = Class.forName("android.os.SystemProperties")
            val get = cls.getMethod("get", String::class.java)
            (get.invoke(null, key) as? String)?.trim()
        } catch (t: Throwable) {
            null
        }
    }

    /** Widevine 设备唯一 ID：随设备/系统分区走，换签名重装都不变 */
    private fun widevineId(): String? {
        var drm: MediaDrm? = null
        return try {
            drm = MediaDrm(UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"))
            val id = drm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID)
            if (id == null || id.isEmpty()) {
                null
            } else {
                val encoded = Base64.encodeToString(id, Base64.NO_WRAP).trim()
                if (isValidId(encoded)) encoded else null
            }
        } catch (t: Throwable) {
            null
        } finally {
            try {
                drm?.close()
            } catch (t: Throwable) {
                // 关闭失败不影响已取到的设备码
            }
        }
    }

    /** 兜底：主板/品牌/机型等硬件属性，不含 OTA 会变的版本字段 */
    private fun buildProps(): List<String> {
        val list = ArrayList<String>()
        fun add(v: String?) {
            val s = v?.trim()
            if (!s.isNullOrEmpty() && s != UNKNOWN) list.add(s)
        }
        add(Build.BOARD)
        add(Build.BRAND)
        add(Build.DEVICE)
        add(Build.HARDWARE)
        add(Build.MANUFACTURER)
        add(Build.MODEL)
        add(Build.PRODUCT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Build.SOC_MANUFACTURER)
            add(Build.SOC_MODEL)
        }
        return list
    }

    private fun hash(raw: String): String {
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            val d = md.digest("$SALT|$raw".toByteArray(Charsets.UTF_8))
            val hex = StringBuilder()
            for (i in 0 until 6) hex.append(String.format(Locale.US, "%02X", d[i].toInt() and 0xFF))
            val s = hex.toString()
            "${s.substring(0, 4)}-${s.substring(4, 8)}-${s.substring(8, 12)}"
        } catch (e: Exception) {
            FALLBACK
        }
    }
}
