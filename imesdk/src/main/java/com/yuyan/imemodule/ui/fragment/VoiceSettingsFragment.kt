package com.yuyan.imemodule.ui.fragment

import android.os.Bundle
import androidx.preference.PreferenceFragmentCompat
import com.yuyan.imemodule.speech.AsrSupport
import com.yuyan.imemodule.speech.TinyAsrModelManager
import com.yuyan.imemodule.utils.addCategory
import com.yuyan.imemodule.utils.addSwitchPreference

class VoiceSettingsFragment : PreferenceFragmentCompat() {

    override fun onResume() {
        super.onResume()
        checkAndRequestMicPermission()
    }

    private fun checkAndRequestMicPermission() {
        val activity = activity ?: return
        val permission = com.hjq.permissions.Permission.RECORD_AUDIO
        if (!com.hjq.permissions.XXPermissions.isGranted(activity, permission)) {
            com.hjq.permissions.XXPermissions.with(activity)
                .permission(permission)
                .request(object : com.hjq.permissions.OnPermissionCallback {
                    override fun onGranted(permissions: MutableList<String>, allGranted: Boolean) {}
                    override fun onDenied(permissions: MutableList<String>, doNotAskAgain: Boolean) {}
                })
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {

            addCategory("离线语音引擎") {
                isIconSpaceReserved = false

                val ctx = requireContext()
                // 内置 TinyASR 模型后台释放（幂等）
                val tinyManager = TinyAsrModelManager(ctx)
                if (!tinyManager.isReady()) {
                    Thread { tinyManager.ensureAssetsInstalled() }.start()
                }

                addSwitchPreference(
                    "离线模型常驻内存",
                    "保持语音引擎常驻，消除首次点击按住说话时的模型加载延时",
                    "asr_keep_engine_alive",
                    false,
                    com.yuyan.imemodule.R.drawable.ic_menu_touch
                ) { isChecked ->
                    val ctx2 = requireContext()
                    Thread {
                        if (isChecked) {
                            AsrSupport.warmup(ctx2)
                        } else {
                            AsrSupport.releaseModel()
                        }
                    }.start()
                }
            }

            addCategory("语音交互模式") {
                isIconSpaceReserved = false

                addSwitchPreference(
                    "提示音",
                    "开始 / 结束说话时播放提示音",
                    "voice_tip_sound_enable",
                    true,
                    com.yuyan.imemodule.R.drawable.ic_menu_sound
                )
                // 语音入口统一为“按住说话、松手结束”，不再提供“点击说话”触发方式设置
            }

            com.yuyan.imemodule.utils.CardPreferenceStyler.stylePreferenceScreen(this)
        }
    }
}
