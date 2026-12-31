package com.yuyan.imemodule.speech

import android.content.Context
import androidx.preference.PreferenceManager

/** 单一 TinyASR 后端的常驻管理：未开启常驻时每次识别用完即释放。 */
internal object AsrSupport {

    private const val PREF_KEEP_ENGINE_ALIVE = "asr_keep_engine_alive"

    @Volatile
    private var warmBackend: AsrBackend? = null

    fun create(context: Context): AsrBackend = warmBackend ?: TinyAsrBackend(context)

    fun getLocalName(context: Context): String? =
        if (TinyAsrModelManager(context).isReady()) "TinyASR" else null

    fun isKeepEngineAlive(context: Context): Boolean =
        PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
            .getBoolean(PREF_KEEP_ENGINE_ALIVE, false)

    fun warmup(context: Context) {
        val appCtx = context.applicationContext
        synchronized(this) {
            if (!isKeepEngineAlive(appCtx)) {
                releaseModel()
                return
            }
            val existing = warmBackend
            if (existing != null) {
                existing.setKeepModelAlive(true)
                return
            }
            val backend = TinyAsrBackend(appCtx)
            if (!backend.initialize()) return
            backend.setKeepModelAlive(true)
            warmBackend = backend
        }
    }

    /** 一次识别会话结束后调用：未开启常驻时立即释放后端句柄。返回是否已释放。 */
    fun releaseIfNotKeptAlive(context: Context): Boolean {
        if (isKeepEngineAlive(context.applicationContext)) return false
        releaseModel()
        return true
    }

    fun setKeepModelAlive(keepAlive: Boolean) {
        synchronized(this) {
            warmBackend?.setKeepModelAlive(keepAlive)
        }
    }

    fun releaseModel() {
        synchronized(this) {
            val backend = warmBackend
            warmBackend = null
            backend?.release()
        }
    }
}
