package com.yuyan.imemodule.keyboard

import com.yuyan.imemodule.R
import com.yuyan.imemodule.application.CustomConstant
import com.yuyan.imemodule.application.Launcher
import com.yuyan.imemodule.data.flower.FlowerTypefaceMode
import com.yuyan.imemodule.data.theme.ThemeManager
import com.yuyan.imemodule.manager.InputModeSwitcher
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.prefs.InputFeedbacks
import com.yuyan.imemodule.prefs.behavior.SkbMenuMode
import com.yuyan.imemodule.prefs.behavior.SymbolMode
import com.yuyan.imemodule.singleton.EnvironmentSingleton
import com.yuyan.imemodule.utils.AppUtil
import com.yuyan.imemodule.utils.KeyboardLoaderUtil
import com.yuyan.imemodule.keyboard.container.ClipBoardContainer
import com.yuyan.imemodule.keyboard.container.InputBaseContainer
import com.yuyan.imemodule.keyboard.container.SettingsContainer
import com.yuyan.imemodule.keyboard.container.SymbolContainer
import com.yuyan.imemodule.service.InputDispatcher

fun onSettingsMenuClick(inputView: InputView, skbMenuMode: SkbMenuMode) {
    if (skbMenuMode != SkbMenuMode.VoiceInput) {
        inputView.imeService.stopSpaceVoiceRecognition(abandon = true)
    }
    when (skbMenuMode) {
        SkbMenuMode.Emojicon -> {
            val currentSymbolContainer = KeyboardManager.instance.currentContainer as? SymbolContainer
            if (currentSymbolContainer != null && currentSymbolContainer.getMenuMode() == SymbolMode.Emojicon) {
                KeyboardManager.instance.switchKeyboardToMain()
            } else {
                KeyboardManager.instance.clearNonMainKeyboards(KeyboardManager.KeyboardType.SYMBOL)
                KeyboardManager.instance.switchKeyboard(KeyboardManager.KeyboardType.SYMBOL)
                inputView.mSkbCandidatesBarView.showEmoji()
                (KeyboardManager.instance.currentContainer as? SymbolContainer)?.setEmojisView(SymbolMode.Emojicon)
            }
        }
        SkbMenuMode.SwitchKeyboard -> {
            val currentContainer = KeyboardManager.instance.currentContainer as? SettingsContainer
            if (currentContainer != null && currentContainer.isSelectModeView) {
                KeyboardManager.instance.switchKeyboardToMain()
            } else {
                KeyboardManager.instance.clearNonMainKeyboards(KeyboardManager.KeyboardType.SETTINGS)
                KeyboardManager.instance.switchKeyboard(KeyboardManager.KeyboardType.SETTINGS)
                (KeyboardManager.instance.currentContainer as? SettingsContainer)?.showSkbSelelctModeView()
            }
        }
        SkbMenuMode.VoiceInput -> {
            // 语音入口（功能菜单项 / 候选栏工具栏麦克风）已改为“按住说话、松手结束”，
            // 由 [onVoiceMenuHoldStart] / [onVoiceMenuHoldEnd] 驱动，不再走点击 toggle
        }
        SkbMenuMode.KeyboardHeight -> {
            KeyboardManager.instance.switchKeyboard()
            KeyboardManager.instance.currentContainer!!.setKeyboardHeight()
        }
        SkbMenuMode.DarkTheme -> {
            val isCurrentlyDark = ThemeManager.activeTheme.isDark
            val targetTheme = if (isCurrentlyDark) {
                ThemeManager.getTheme("NordLight") ?: com.yuyan.imemodule.data.theme.ThemePreset.NordLight
            } else {
                ThemeManager.getTheme("NordDark") ?: com.yuyan.imemodule.data.theme.ThemePreset.NordDark
            }
            ThemeManager.prefs.followSystemDayNightTheme.setValue(false)
            ThemeManager.setNormalModeTheme(targetTheme)
            ThemeManager.activeTheme = targetTheme
            inputView.updateTheme()
        }
        SkbMenuMode.Feedback -> {
            // 「静音30分」：点一下从当前时刻起静音 30 分钟，到点自动恢复；静音中再点则取消
            val wasMuted = InputFeedbacks.isTemporaryMuteActive()
            if (wasMuted) {
                InputFeedbacks.cancelTemporaryMute()
            } else {
                InputFeedbacks.startTemporaryMute(30)
            }
            // 点完直接回到主输入界面，不再停在功能菜单里（下次打开菜单时文案已是新的剩余时间）
            KeyboardManager.instance.switchKeyboardToMain()
            inputView.resetToIdleState()
            inputView.updateCandidateBar()
            // 回到主界面后再弹提示：直接画在键盘视图上，系统 Toast 在该 ROM 上看不见
            val tipText = if (wasMuted) R.string.sound_mute_canceled else R.string.sound_mute_started
            inputView.showTransientTip(inputView.context.getString(tipText))
        }
        SkbMenuMode.Theme -> {
            KeyboardManager.instance.switchKeyboard()
            AppUtil.launchSettingsToTheme(Launcher.instance.context, initialTab = 1)
        }
        SkbMenuMode.NumberRow -> {
            val abcNumberLine = AppPrefs.getInstance().keyboardSetting.abcNumberLine.getValue()
            AppPrefs.getInstance().keyboardSetting.abcNumberLine.setValue(!abcNumberLine)
            //更换键盘模式后 重亲加载键盘
            KeyboardLoaderUtil.instance.changeSKBNumberRow()
            KeyboardManager.instance.clearKeyboard()
            KeyboardManager.instance.switchKeyboard()
        }
        SkbMenuMode.JianFan -> {
            val chineseFanTi = AppPrefs.getInstance().input.chineseFanTi.getValue()
            AppPrefs.getInstance().input.chineseFanTi.setValue(!chineseFanTi)
            InputDispatcher.nativeUpdateImeOption()
            KeyboardManager.instance.switchKeyboard()
            // 切换后按新状态给个键盘上方的轻提示
            val tipText = if (chineseFanTi) R.string.switch_to_simplified_tip else R.string.switch_to_traditional_tip
            inputView.showTransientTip(inputView.context.getString(tipText))
        }
        SkbMenuMode.LockEnglish -> {
            val keyboardLockEnglish = AppPrefs.getInstance().input.keyboardLockEnglish.getValue()
            AppPrefs.getInstance().input.keyboardLockEnglish.setValue(!keyboardLockEnglish)
            KeyboardManager.instance.switchKeyboard()
        }
        SkbMenuMode.SymbolShow -> {
            val keyboardSymbol = AppPrefs.getInstance().keyboardSetting.keyboardSymbol.getValue()
            AppPrefs.getInstance().keyboardSetting.keyboardSymbol.setValue(!keyboardSymbol)
            KeyboardManager.instance.clearKeyboard()
            KeyboardManager.instance.switchKeyboard()
        }
        SkbMenuMode.Mnemonic -> {
            val keyboardMnemonic = AppPrefs.getInstance().keyboardSetting.keyboardMnemonic.getValue()
            AppPrefs.getInstance().keyboardSetting.keyboardMnemonic.setValue(!keyboardMnemonic)
            KeyboardLoaderUtil.instance.clearKeyboardMap()
            KeyboardManager.instance.clearKeyboard()
            KeyboardManager.instance.switchKeyboard()
        }
        SkbMenuMode.EmojiInput -> {
            val emojiInput = AppPrefs.getInstance().input.emojiInput.getValue()
            AppPrefs.getInstance().input.emojiInput.setValue(!emojiInput)
            InputDispatcher.nativeUpdateImeOption()
            KeyboardManager.instance.switchKeyboard()
        }
        SkbMenuMode.Settings -> AppUtil.launchSettings(Launcher.instance.context)
        SkbMenuMode.OneHanded -> {
            val enable = !AppPrefs.getInstance().keyboardSetting.oneHandedModSwitch.getValue()
            if (enable) {
                EnvironmentSingleton.instance.keyboardModeFloat = false
            }
            AppPrefs.getInstance().keyboardSetting.oneHandedModSwitch.setValue(enable)
            EnvironmentSingleton.instance.initData()
            KeyboardLoaderUtil.instance.clearKeyboardMap()
            KeyboardManager.instance.clearKeyboard()
            KeyboardManager.instance.switchKeyboard()
        }
        SkbMenuMode.FlowerTypeface -> {
            CustomConstant.flowerTypeface = if(CustomConstant.flowerTypeface == FlowerTypefaceMode.Disabled) FlowerTypefaceMode.Strikethrough else FlowerTypefaceMode.Disabled
            inputView.mSkbCandidatesBarView.showFlowerTypeface()
            KeyboardManager.instance.switchKeyboard()
        }
        SkbMenuMode.FloatKeyboard -> {
            val keyboardModeFloat = EnvironmentSingleton.instance.keyboardModeFloat
            EnvironmentSingleton.instance.keyboardModeFloat = !keyboardModeFloat
            EnvironmentSingleton.instance.initData()
            KeyboardLoaderUtil.instance.clearKeyboardMap()
            KeyboardManager.instance.clearKeyboard()
            KeyboardManager.instance.switchKeyboard()
        }
        SkbMenuMode.ClipBoard, SkbMenuMode.Phrases -> {
            val currentContainer = KeyboardManager.instance.currentContainer as? ClipBoardContainer
            if (currentContainer != null && currentContainer.getMenuMode() == skbMenuMode) {
                KeyboardManager.instance.switchKeyboardToMain()
            } else {
                KeyboardManager.instance.clearNonMainKeyboards(KeyboardManager.KeyboardType.ClipBoard)
                KeyboardManager.instance.switchKeyboard(KeyboardManager.KeyboardType.ClipBoard)
                (KeyboardManager.instance.currentContainer as? ClipBoardContainer)?.showClipBoardView(skbMenuMode)
            }
            inputView.updateCandidateBar()
        }
        SkbMenuMode.Custom -> {
            KeyboardManager.instance.clearNonMainKeyboards(KeyboardManager.KeyboardType.SETTINGS)
            KeyboardManager.instance.switchKeyboard(KeyboardManager.KeyboardType.SETTINGS)
            val settingsContainer = KeyboardManager.instance.currentContainer as? SettingsContainer
            settingsContainer?.showSettingsView()
            settingsContainer?.enableDragItem(true)
        }
        SkbMenuMode.CloseSKB -> {
            inputView.requestHideSelf()
        }
        SkbMenuMode.SettingsMenu -> {
            val currentContainer = KeyboardManager.instance.currentContainer as? SettingsContainer
            if (currentContainer != null && !currentContainer.isSelectModeView) {
                KeyboardManager.instance.switchKeyboardToMain()
            } else {
                KeyboardManager.instance.clearNonMainKeyboards(KeyboardManager.KeyboardType.SETTINGS)
                KeyboardManager.instance.switchKeyboard(KeyboardManager.KeyboardType.SETTINGS)
                (KeyboardManager.instance.currentContainer as? SettingsContainer)?.showSettingsView()
                inputView.updateCandidateBar()
            }
        }
        SkbMenuMode.CandidatesMore -> {
            val inputBaseContainer = KeyboardManager.instance.currentContainer as? InputBaseContainer
            if (inputBaseContainer != null) {
                inputBaseContainer.toggleCandidatesMore()
                inputView.updateCandidateBar()
            }
        }
        SkbMenuMode.LockClipBoard -> {
            CustomConstant.lockClipBoardEnable = !CustomConstant.lockClipBoardEnable
        }
        SkbMenuMode.TextEdit -> {
            InputModeSwitcher.switchModeForUserKey(
                if(InputModeSwitcher.isTextEditSkb) InputModeSwitcher.USER_KEYCODE_RETURN
                else InputModeSwitcher.USER_KEYCODE_TEXTEDIT)
        }
        SkbMenuMode.Tab -> {
            inputView.imeService.sendCombinationKeyEvents(android.view.KeyEvent.KEYCODE_TAB)
        }
        else ->{}
    }
}

/**
 * 语音入口（功能菜单项 / 候选栏工具栏麦克风）按下：开始语音识别。
 * 与松手时的 [onVoiceMenuHoldEnd] 配对，实现“按住说话、松手结束”。
 *
 * 注意：功能菜单里按住时不在按下瞬间切回主键盘（切键盘会移除菜单条目视图、收不到松手事件），
 * 松手结束识别后再切回主键盘。
 */
fun onVoiceMenuHoldStart(inputView: InputView) {
    val voicePanel = KeyboardManager.instance.currentContainer as? com.yuyan.imemodule.keyboard.container.VoiceKeyboardContainer
    if (voicePanel != null) {
        voicePanel.startVoiceRecognitionByHold()
        return
    }
    inputView.imeService.startSpaceVoiceRecognition()
}

/**
 * 语音入口松手 / 取消：结束识别。
 * @param abandon 为 true（手势被取消、滑出等）时丢弃本次识别结果不上屏
 */
fun onVoiceMenuHoldEnd(inputView: InputView, abandon: Boolean = false) {
    val voicePanel = KeyboardManager.instance.currentContainer as? com.yuyan.imemodule.keyboard.container.VoiceKeyboardContainer
    if (voicePanel != null) {
        voicePanel.stopVoiceRecognitionByHold(abandon)
        return
    }
    // 在功能菜单里松手：先切回主键盘，再结束识别，保证识别结果在主界面上屏
    if (!abandon && KeyboardManager.instance.currentContainer is SettingsContainer) {
        KeyboardManager.instance.switchKeyboardToMain()
    }
    inputView.imeService.stopSpaceVoiceRecognition(abandon = abandon)
}

/**
 * 语音入口统一的“按住说话”触摸处理：
 * 按下 → [onStart]；抬起 → [onEnd] 且 abandon=false；被取消（滑动 / 手势打断）→ [onEnd] 且 abandon=true。
 */
fun onVoiceHoldTouchEvent(
    event: android.view.MotionEvent,
    onStart: () -> Unit,
    onEnd: (abandon: Boolean) -> Unit
): Boolean {
    when (event.actionMasked) {
        android.view.MotionEvent.ACTION_DOWN -> {
            onStart()
            return true
        }
        android.view.MotionEvent.ACTION_UP -> {
            onEnd(false)
            return true
        }
        android.view.MotionEvent.ACTION_CANCEL -> {
            onEnd(true)
            return true
        }
    }
    // 其余事件（MOVE 等）也消费掉，保证按住期间松手事件仍回到条目本身
    return true
}