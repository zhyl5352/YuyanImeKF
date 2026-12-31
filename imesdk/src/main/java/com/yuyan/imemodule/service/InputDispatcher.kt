package com.yuyan.imemodule.service

import android.view.KeyEvent
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.inputmethod.RimeEngine

object InputDispatcher {

    // 初始化输入法
    @Synchronized
    fun initImeSchema(schema: String, force: Boolean = false) {
        // 14 键布局绝不挂独立 prism / 现场部署：pinyin_14key 依赖共享的 68MB pinyin.table.bin，
        // deployRimeSchemaFile 会触发 librime 全量部署重编词库，把预置配套的音节编号打乱，
        // 表现为「切一次 14 键再返回，9宫/全键盘全部映射错乱」。
        // 这里归一到预置的健康全拼方案 pinyin，A~N 键码由 Kotlin 层解码成全拼后重放给引擎。
        val actual = if (schema == com.yuyan.imemodule.application.CustomConstant.SCHEMA_ZH_14KEY)
            com.yuyan.imemodule.application.CustomConstant.SCHEMA_ZH_QWERTY else schema
        if (actual.isNotEmpty() && (force || getCurrentRimeSchema() != actual)) {
            // 按需挂载方案码表（如笔画 scheme 仅在切换时解压 43MB 码表）
            com.yuyan.imemodule.application.Launcher.instance.ensureSchemeCopied(actual)
            var switched = RimeEngine.selectSchema(actual)
            if (!switched) {
                // 码表缺失时引擎会保持旧方案，键面却已经换成新方案——表现就是「助记变了、出字没变」。
                // 补一次方案文件再选，仍失败就记下现场，方便真机上定位到底是哪套方案没装上。
                com.yuyan.imemodule.application.Launcher.instance.ensureSchemeCopied(actual)
                switched = RimeEngine.selectSchema(actual)
                if (!switched) {
                    android.util.Log.w(
                        "InputDispatcher",
                        "selectSchema 失败: 目标=$actual, 引擎仍在=${getCurrentRimeSchema()}"
                    )
                }
            }
            nativeUpdateImeOption()
        }
    }

    fun getCurrentRimeSchema(): String {
        return RimeEngine.getCurrentRimeSchema()
    }

    // 传入一个键码
    fun inputKeyCode(event: KeyEvent) {
        DictDecoder.inputAction()
        RimeEngine.onNormalKey(event)
    }

    // 是否输入完毕，等待上屏。
    val isFinish: Boolean
        get() = RimeEngine.isFinish()

    // 选择某个候选拼音
    fun selectPrefix(index: Int) {
        // 14 键的「备选发音」是 Kotlin 层按全拼规则推断出来的，不是引擎的拼音分段，
        // 不能交给 native selectPinyin（它会按 A~N 键码串重排 composition）。
        if (com.yuyan.imemodule.manager.InputModeSwitcher.skbLayout ==
            com.yuyan.imemodule.manager.InputModeSwitcher.MASK_SKB_LAYOUT_14KEY
        ) {
            com.yuyan.inputmethod.util.Pinyin14Decoder.select(index)
            RimeEngine.replay14Key()
            return
        }
        DictDecoder.selectPrefix()
        RimeEngine.selectPinyin(index)
    }

    // 执行选择动作，选择了index指向的词语
    fun getWordSelectedWord(index: Int) {
        if (DictDecoder.isAssociate) RimeEngine.selectAssociation(index)
        else if(!isFinish)RimeEngine.selectCandidate(index)
    }

    // 删除操作
    fun deleteAction() {
        if (DictDecoder.popStrokeFilter()) {
            return
        }
        DictDecoder.deleteAction()
        RimeEngine.onDeleteKey()
    }

    // 重置输入状态
    fun reset() {
        DictDecoder.reset()
        RimeEngine.reset()
    }

    // 释放内存
    fun resetIme() {
        RimeEngine.destroy()
        initImeSchema(AppPrefs.getInstance().internal.pinyinModeRime.getValue(), force = true)
    }

    // 根据输入的字符查询候选词
    fun predictAssociationWords(words: String) {
        DictDecoder.getAssociateWord()
        RimeEngine.predictAssociationWords(words)
    }

    // 刷新引擎配置
    fun nativeUpdateImeOption() {
        val chineseFanTi = AppPrefs.getInstance().input.chineseFanTi.getValue()
        RimeEngine.setImeOption("traditionalization", chineseFanTi)
        val emojiInput = AppPrefs.getInstance().input.emojiInput.getValue()
        RimeEngine.setImeOption("emoji", emojiInput)
        val cnEnInput = AppPrefs.getInstance().input.cnEnInput.getValue()
        RimeEngine.setImeOption("echo", cnEnInput)
    }

    fun setCharCase(charCase: Int) {
        RimeEngine.setCharCase(charCase)
    }
}
