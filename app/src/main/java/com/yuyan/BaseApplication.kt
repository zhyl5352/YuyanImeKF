package com.yuyan

import android.app.Application
import com.yuyan.imemodule.application.Launcher
import com.yuyan.imemodule.speech.TinyAsrModelManager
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
        // 内置模型随 APK 提供，首次安装须释放到 filesDir 才能识别。此前只在
        // 语音设置界面触发释放，导致装完直接按住说话会提示「模型未就绪」、
        // 必须先手动进一次语音设置。这里在 App 启动时后台异步释放（幂等，
        // 约 50MB IO），用户直接用语音即已就绪，不必再进设置界面。
        Thread { TinyAsrModelManager(baseContext).ensureAssetsInstalled() }.start()
    }
}
