package me.weishu.kernelsu.ui.gate

import android.content.Context

/**
 * 卡密门禁的本地凭据读取：与 [GateActivity] 共用同一份 SharedPreferences。
 *
 * 只读 `passed_at`（最近一次验证通过的时刻），不发网络请求 —— 管理器内部各处调用它做
 * 二次校验时不能因为断网而阻塞。真正向服务端复核发生在 [GateActivity] 启动页里。
 */
object Gate {
    private const val PREFS = "sb_activation"
    private const val PASSED_AT = "passed_at"

    /** 网络不可用时的放行窗口，与 GateActivity.OFFLINE_GRACE_MS 保持一致（7 天）。 */
    private const val OFFLINE_GRACE_MS = 7L * 24 * 60 * 60 * 1000

    fun passed(context: Context): Boolean = runCatching {
        val at = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(PASSED_AT, 0L)
        at > 0L && System.currentTimeMillis() - at < OFFLINE_GRACE_MS
    }.getOrDefault(false)
}
