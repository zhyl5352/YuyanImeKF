package com.yuyan.imemodule.keyboard.container

import android.annotation.SuppressLint
import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.hjq.permissions.OnPermissionCallback
import com.hjq.permissions.Permission
import com.hjq.permissions.XXPermissions
import com.yuyan.imemodule.data.theme.ThemeManager
import com.yuyan.imemodule.entity.keyboard.SoftKey
import com.yuyan.imemodule.keyboard.InputView
import com.yuyan.imemodule.service.DictDecoder
import com.yuyan.imemodule.service.VoiceRecognitionHandler
import com.yuyan.imemodule.speech.RecognitionState
import com.yuyan.imemodule.ui.keyboard.VoiceKeyboardLayout
import com.yuyan.imemodule.utils.DevicesUtils

@SuppressLint("ViewConstructor")
class VoiceKeyboardContainer(context: Context, inputView: InputView) : BaseContainer(context, inputView) {

    private var voiceState by mutableStateOf(RecognitionState.IDLE)
    private var voiceAmplitude by mutableFloatStateOf(0f)
    private var voiceSpectrum by mutableStateOf(FloatArray(16))
    private var isVoiceActive by mutableStateOf(false)

    /** 对外暴露面板自身聆听态，供顶层工具栏麦克风图标判断变红 / 呼吸动画 */
    fun isVoiceListening(): Boolean = isVoiceActive

    /** 正在等待录音权限授权的“按住说话”启动请求；松手时置 false，授权回调据此决定是否还启动 */
    private var voiceStartPending = false

    /** 供语音入口（功能菜单 / 工具栏麦克风）按住说话调用：开始识别 */
    fun startVoiceRecognitionByHold() {
        if (isVoiceActive) return
        checkAndStartVoice()
    }

    /** 供语音入口松手 / 取消调用：结束识别；[abandon] 为 true 时丢弃本次识别结果不上屏 */
    fun stopVoiceRecognitionByHold(abandon: Boolean = false) {
        voiceStartPending = false
        if (!isVoiceActive) return
        updateVoiceActive(false)
        DevicesUtils.tryVibrate(this@VoiceKeyboardContainer, isRelease = true)
        com.yuyan.imemodule.utils.VoicePromptTone.playStop()
        if (abandon) {
            voiceHandler.abandonSession()
            voiceHandler.stopRecognition()
        } else {
            voiceHandler.finishRecognition()
        }
    }

    /** 统一变更聆听态，并刷新顶层工具栏语音条目的颜色与动画 */
    private fun updateVoiceActive(active: Boolean) {
        isVoiceActive = active
        inputView.mSkbCandidatesBarView.refreshVoiceToolbarItem()
    }

    private val voiceHandler = VoiceRecognitionHandler(
        context = context,
        onStateChanged = { state ->
            voiceState = state.voiceRecognitionState
            if (state.voiceRecognitionState == RecognitionState.ERROR) {
                if (isVoiceActive) com.yuyan.imemodule.utils.VoicePromptTone.playStop()
                updateVoiceActive(false)
                val isModelReady = com.yuyan.imemodule.speech.TinyAsrModelManager(context).isReady()
                val msg = if (isModelReady) "语音引擎启动异常，请重试" else "TinyASR 模型未就绪"
                inputView.showTransientTip(msg)
            }
        },
        getState = { com.yuyan.imemodule.service.VoiceState(voiceRecognitionState = voiceState) },
        getInputConnection = { inputView.imeService.currentInputConnection },
        onVoiceComplete = {
            // 语音键盘里同样有开始/结束提示音，和候选栏语音按钮保持一致
            if (isVoiceActive) com.yuyan.imemodule.utils.VoicePromptTone.playStop()
            updateVoiceActive(false)
        },
        onAmplitudeChanged = { amp -> voiceAmplitude = amp },
        onSpectrumChanged = { spec -> voiceSpectrum = spec },
        onShowTip = { inputView.showTransientTip(it) }
    )

    init {
        voiceHandler.initialize()

        val composeView = ComposeView(context).apply {
            layoutParams = ConstraintLayout.LayoutParams(
                ConstraintLayout.LayoutParams.MATCH_PARENT,
                ConstraintLayout.LayoutParams.MATCH_PARENT
            ).apply {
                topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
                startToStart = ConstraintLayout.LayoutParams.PARENT_ID
                endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
            }
            setViewTreeLifecycleOwner(inputView.imeService)
            setViewTreeSavedStateRegistryOwner(inputView.imeService)
            setViewTreeViewModelStoreOwner(inputView.imeService)
            setContent {
                val theme = ThemeManager.activeTheme
                val customTypeface = com.yuyan.imemodule.data.theme.CustomFontManager.getTypeface(context)
                val fontFamily = customTypeface?.let { androidx.compose.ui.text.font.FontFamily(it) } ?: androidx.compose.ui.text.font.FontFamily.Default
                VoiceKeyboardLayout(
                    keyBackgroundColor = androidx.compose.ui.graphics.Color(theme.keyBackgroundColor),
                    keyTextColor = androidx.compose.ui.graphics.Color(theme.keyTextColor),
                    specialKeyBackgroundColor = androidx.compose.ui.graphics.Color(theme.functionKeyBackgroundColor),
                    keyboardBackgroundColor = androidx.compose.ui.graphics.Color(theme.keyboardColor),
                    accentKeyBackgroundColor = androidx.compose.ui.graphics.Color(theme.accentKeyBackgroundColor),
                    keyPressHighlightColor = androidx.compose.ui.graphics.Color(theme.keyPressHighlightColor),
                    fontFamily = fontFamily,
                    isDarkTheme = theme.isDark,
                    bottomActive = isVoiceActive || voiceState == RecognitionState.LISTENING || voiceState == RecognitionState.PROCESSING,
                    recognitionState = voiceState,
                    amplitude = voiceAmplitude,
                    spectrum = voiceSpectrum,
                    onDeleteClick = {
                        DevicesUtils.tryVibrate(this@VoiceKeyboardContainer)
                        DevicesUtils.tryPlayKeyDown(KeyEvent.KEYCODE_DEL)
                        inputView.responseKeyEvent(SoftKey(KeyEvent.KEYCODE_DEL))
                    },
                    onDeleteRepeat = {
                        inputView.responseKeyEvent(SoftKey(KeyEvent.KEYCODE_DEL))
                    },
                    onClearAll = {
                        DevicesUtils.tryVibrate(this@VoiceKeyboardContainer)
                        DevicesUtils.tryPlayKeyDown(KeyEvent.KEYCODE_DEL)
                        if (!DictDecoder.isCandidatesEmpty) {
                            DictDecoder.reset()
                            inputView.updateCandidateBar()
                        } else {
                            inputView.imeService.deleteSurroundingText(10000, 10000)
                        }
                    },
                    onSendClick = {
                        DevicesUtils.tryVibrate(this@VoiceKeyboardContainer)
                        DevicesUtils.tryPlayKeyDown(KeyEvent.KEYCODE_ENTER)
                        voiceHandler.sealPendingForSend()
                        inputView.imeService.sendEnterKeyEvent()
                    },
                    onStartVoice = {
                        startVoiceRecognitionByHold()
                    },
                    onStopVoice = {
                        stopVoiceRecognitionByHold(abandon = false)
                    },
                    onCursorMove = { direction ->
                        inputView.imeService.moveCursorSafely(direction)
                    }
                )
            }
        }
        addView(composeView)
    }

    private fun checkAndStartVoice() {
        val tinyManager = com.yuyan.imemodule.speech.TinyAsrModelManager(context)
        if (!tinyManager.isReady()) {
            // App 启动已在后台释放内置模型；此处补触发兜底（幂等），提示稍后重试
            Thread { tinyManager.ensureAssetsInstalled() }.start()
            inputView.showTransientTip("TinyASR 模型正在初始化，请稍后重试")
            return
        }
        val permission = Permission.RECORD_AUDIO
        if (XXPermissions.isGranted(context, permission)) {
            voiceStartPending = false
            updateVoiceActive(true)
            DevicesUtils.tryVibrate(this@VoiceKeyboardContainer, isRelease = false)
            com.yuyan.imemodule.utils.VoicePromptTone.playStart()
            voiceHandler.startRecognition()
        } else {
            voiceStartPending = true
            Toast.makeText(context, "语音输入需要麦克风权限，请允许录音权限", Toast.LENGTH_LONG).show()
            XXPermissions.with(context)
                .permission(permission)
                .request(object : OnPermissionCallback {
                    override fun onGranted(permissions: MutableList<String>, allGranted: Boolean) {
                        // 授权完成前已松手（或已取消）：不再启动，避免“松手后还在听”
                        if (!allGranted || !voiceStartPending) return
                        voiceStartPending = false
                        updateVoiceActive(true)
                        DevicesUtils.tryVibrate(this@VoiceKeyboardContainer, isRelease = false)
                        com.yuyan.imemodule.utils.VoicePromptTone.playStart()
                        voiceHandler.startRecognition()
                    }

                    override fun onDenied(permissions: MutableList<String>, doNotAskAgain: Boolean) {
                        voiceStartPending = false
                        Toast.makeText(context, "未获取麦克风权限，请在系统设置中允许录音权限", Toast.LENGTH_SHORT).show()
                        XXPermissions.startPermissionActivity(context, permissions)
                    }
                })
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        return super.dispatchTouchEvent(ev)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!voiceHandler.isInitialized()) {
            voiceHandler.initialize()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        voiceStartPending = false
        updateVoiceActive(false)
        voiceHandler.abandonSession()
        voiceHandler.stopRecognition()
    }
}
