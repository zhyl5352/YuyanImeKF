package com.yuyan

import android.app.Application
import com.yuyan.imemodule.application.Launcher
import com.yuyan.imemodule.utils.CrashHandler

/**
 * Applicaiton入口
 * @since 2019/6/18
 */
class BaseApplication : Application(){
    override fun onCreate() {
        super.onCreate()
        CrashHandler.instance.init(this)
        Launcher.instance.initData(baseContext)
        // 离线语音只保留 TinyASR，native 库在首次识别时由后端按需加载。
    }
}
