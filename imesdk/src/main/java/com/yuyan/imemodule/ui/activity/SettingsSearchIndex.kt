package com.yuyan.imemodule.ui.activity

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import com.yuyan.imemodule.R
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.prefs.ManagedPreferenceCategory
import com.yuyan.imemodule.prefs.ManagedPreferenceUi

/** 主设置页里不是「跳转到子页」的特殊入口 */
enum class SettingsMainAction {
    ENABLE_IME,
    PICK_IME,
    TEST_INPUT_BOX,
}

data class SettingsMainItem(
    @StringRes val titleRes: Int? = null,
    val titleStr: String? = null,
    @StringRes val summaryRes: Int? = null,
    val summaryStr: String? = null,
    @DrawableRes val iconRes: Int = 0,
    @IdRes val destinationId: Int? = null,
    val action: SettingsMainAction? = null,
)

data class SettingsMainGroup(
    @StringRes val titleRes: Int? = null,
    val titleStr: String? = null,
    val items: List<SettingsMainItem>,
)

/**
 * 主设置页入口的单一数据源：ImeSettingsFragment 与顶部搜索共用，
 * 新增/调整入口时只改这里，搜索结果不会与设置页脱节。
 */
object SettingsMainEntries {
    val groups: List<SettingsMainGroup>
        get() = listOf(
            SettingsMainGroup(
                titleRes = R.string.input_methods,
                items = listOf(
                    SettingsMainItem(
                        titleRes = R.string.enable_ime,
                        summaryStr = "在系统设置中启用语燕输入法",
                        iconRes = R.drawable.ic_menu_language,
                        action = SettingsMainAction.ENABLE_IME,
                    ),
                    SettingsMainItem(
                        titleStr = "选择输入法",
                        summaryStr = "将语燕输入法设为当前输入法",
                        iconRes = R.drawable.ic_menu_keyboard_switcher,
                        action = SettingsMainAction.PICK_IME,
                    ),
                    SettingsMainItem(
                        titleStr = "测试输入框",
                        summaryStr = "试打并测试候选词与键盘效果",
                        iconRes = R.drawable.ic_menu_keyboard,
                        action = SettingsMainAction.TEST_INPUT_BOX,
                    ),
                ),
            ),
            SettingsMainGroup(
                titleRes = R.string.keyboard,
                items = listOf(
                    SettingsMainItem(
                        titleRes = R.string.theme,
                        summaryStr = "皮肤壁纸、按键配色与外观定制",
                        iconRes = R.drawable.ic_menu_theme,
                        destinationId = R.id.themeFragment,
                    ),
                    SettingsMainItem(
                        titleRes = R.string.keyboard_feedback,
                        summaryStr = "按键音效、振动反馈与键缝光效",
                        iconRes = R.drawable.ic_menu_touch,
                        destinationId = R.id.keyboardFeedbackFragment,
                    ),
                    SettingsMainItem(
                        titleRes = R.string.setting_ime_keyboard,
                        summaryStr = "键盘布局、按键高度与划动设置",
                        iconRes = R.drawable.ic_menu_keyboard,
                        destinationId = R.id.keyboardSettingFragment,
                    ),
                    SettingsMainItem(
                        titleStr = "按键客制化",
                        summaryStr = "单个按键上滑符号、手势与外观独立定制",
                        iconRes = R.drawable.ic_menu_custom,
                        destinationId = R.id.keyCustomizationFragment,
                    ),
                ),
            ),
            SettingsMainGroup(
                titleStr = "方案与数据",
                items = listOf(
                    SettingsMainItem(
                        titleRes = R.string.setting_ime_input,
                        summaryStr = "拼音、双拼方案与出词习惯",
                        iconRes = R.drawable.ic_menu_setting,
                        destinationId = R.id.inputSettingsFragment,
                    ),
                    SettingsMainItem(
                        titleStr = "语音转文字",
                        summaryStr = "离线语音识别引擎与模型设置",
                        iconRes = R.drawable.ic_menu_voice,
                        destinationId = R.id.voiceSettingsFragment,
                    ),
                    SettingsMainItem(
                        titleRes = R.string.clipboard,
                        summaryStr = "剪切板历史与常用语",
                        iconRes = R.drawable.ic_menu_clipboard,
                        destinationId = R.id.clipboardSettingsFragment,
                    ),
                    SettingsMainItem(
                        titleStr = "用户词库",
                        summaryStr = "扩展词库导入与常用语设置",
                        iconRes = R.drawable.ic_menu_phrases,
                        destinationId = R.id.dictSettingsFragment,
                    ),
                    SettingsMainItem(
                        titleRes = R.string.data_privacy,
                        summaryRes = R.string.data_privacy_summary,
                        iconRes = R.drawable.ic_menu_privacy,
                        destinationId = R.id.dataPrivacyFragment,
                    ),
                ),
            ),
            SettingsMainGroup(
                items = listOf(
                    SettingsMainItem(
                        titleRes = R.string.about,
                        summaryStr = "版本信息、开源协议与团队",
                        iconRes = R.drawable.ic_menu_feedback,
                        destinationId = R.id.aboutFragment,
                    ),
                ),
            ),
        )
}

/** 搜索命中后可直接执行或跳转的一条功能入口 */
data class SettingsSearchEntry(
    val title: String,
    val summary: String,
    val category: String,
    @IdRes val destinationId: Int? = null,
    val prefKey: String? = null,
    val action: SettingsMainAction? = null,
    val keywords: String = "",
) {
    val haystack: String
        get() = "$title $summary $category $keywords".lowercase()
}

object SettingsSearchIndex {

    /** 常用口语化别名，让「生僻字」这类说法也能搜到对应设置项 */
    private fun aliasFor(key: String): String = when (key) {
        "chinese_char_filter_mode_v1" -> "生僻字 罕见字 字库 汉字 过滤 扩展区"
        "filter_mode" -> "首笔画 笔画 筛选"
        "keyboard_height_ratio" -> "键盘高度 高度调节"
        "double_pinyin_schema_mode" -> "双拼 方案 飞派 自然码"
        "lx17_schema_mode" -> "乱序17 17键 方案"
        "chinese_association_mode_v2" -> "联想 候选"
        "keyboard_menu_lock_english_enable" -> "英文 锁定"
        "search_english_cell_enable" -> "英文 补全 单词"
        else -> ""
    }

    private fun uiTexts(context: Context, ui: ManagedPreferenceUi<*>): Pair<String, String> {
        val title = when (ui) {
            is ManagedPreferenceUi.Category -> context.getString(ui.title)
            is ManagedPreferenceUi.Switch -> context.getString(ui.title)
            is ManagedPreferenceUi.SwitchAction -> context.getString(ui.title)
            is ManagedPreferenceUi.SwitchList<*> -> context.getString(ui.title)
            is ManagedPreferenceUi.SwitchSeekBarInt -> context.getString(ui.title)
            is ManagedPreferenceUi.SegmentedInt -> context.getString(ui.title)
            is ManagedPreferenceUi.StringList<*> -> context.getString(ui.title)
            is ManagedPreferenceUi.SegmentedList<*> -> context.getString(ui.title)
            is ManagedPreferenceUi.EditTextInt -> context.getString(ui.title)
            is ManagedPreferenceUi.SeekBarInt -> context.getString(ui.title)
            is ManagedPreferenceUi.TwinTheme ->
                context.getString(ui.lightTitleRes) + " / " + context.getString(ui.darkTitleRes)
            is ManagedPreferenceUi.TwinSeekBarInt -> context.getString(ui.title)
            is ManagedPreferenceUi.CustomAction -> ui.titleStr
            else -> ""
        }
        val summary = when (ui) {
            is ManagedPreferenceUi.Switch -> ui.summary?.let { context.getString(it) } ?: ""
            is ManagedPreferenceUi.SwitchAction -> ui.summary?.let { context.getString(it) } ?: ""
            is ManagedPreferenceUi.SegmentedInt -> ui.summary?.let { context.getString(it) } ?: ""
            is ManagedPreferenceUi.SwitchList<*> -> ui.entryLabels.joinToString(" ") { context.getString(it) }
            is ManagedPreferenceUi.StringList<*> -> ui.entryLabels.joinToString(" ") { context.getString(it) }
            is ManagedPreferenceUi.SegmentedList<*> -> ui.entryLabels.joinToString(" ") { context.getString(it) }
            is ManagedPreferenceUi.CustomAction -> ui.summaryStr
            else -> ""
        }
        return title to summary
    }

    /** 构建「主入口 + 各 ManagedPreference 子页具体设置项」的完整索引 */
    fun build(context: Context): List<SettingsSearchEntry> {
        val result = ArrayList<SettingsSearchEntry>()

        SettingsMainEntries.groups.forEach { group ->
            val category = group.titleStr ?: group.titleRes?.let { context.getString(it) } ?: ""
            group.items.forEach { item ->
                // 测试输入框是内嵌输入控件，不是可跳转的功能入口
                if (item.action == SettingsMainAction.TEST_INPUT_BOX) return@forEach
                result += SettingsSearchEntry(
                    title = item.titleStr ?: item.titleRes?.let { context.getString(it) } ?: "",
                    summary = item.summaryStr ?: item.summaryRes?.let { context.getString(it) } ?: "",
                    category = category,
                    destinationId = item.destinationId,
                    action = item.action,
                    keywords = when (item.action) {
                        SettingsMainAction.ENABLE_IME -> "启用 输入法 开启"
                        SettingsMainAction.PICK_IME -> "选择 切换 输入法"
                        SettingsMainAction.TEST_INPUT_BOX -> "测试 试打 输入框"
                        else -> ""
                    },
                )
            }
        }

        val prefs = AppPrefs.getInstance()
        val providers: List<Pair<Int, ManagedPreferenceCategory>> = listOf(
            R.id.inputSettingsFragment to prefs.input,
            R.id.keyboardSettingFragment to prefs.keyboardSetting,
            R.id.otherSettingsFragment to prefs.other,
            R.id.clipboardSettingsFragment to prefs.clipboard,
        )
        providers.forEach { (destination, provider) ->
            val pageTitle = context.getString(provider.title)
            provider.managedPreferencesUi.forEach { ui ->
                if (ui is ManagedPreferenceUi.Category) return@forEach
                val (title, summary) = uiTexts(context, ui)
                if (title.isBlank()) return@forEach
                result += SettingsSearchEntry(
                    title = title,
                    summary = summary,
                    category = pageTitle,
                    destinationId = destination,
                    prefKey = ui.key.ifEmpty { null },
                    keywords = aliasFor(ui.key),
                )
            }
        }
        return result
    }

    /** 按标题 / 摘要 / 分类 / 别名匹配，标题命中优先，多关键词按空格分词取交集 */
    fun query(entries: List<SettingsSearchEntry>, raw: String): List<SettingsSearchEntry> {
        val trimmed = raw.trim().lowercase()
        if (trimmed.isEmpty()) return emptyList()
        val tokens = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
        return entries.mapNotNull { entry ->
            val title = entry.title.lowercase()
            val score = when {
                title == trimmed -> 0
                title.startsWith(trimmed) -> 1
                title.contains(trimmed) -> 2
                tokens.isNotEmpty() && tokens.all { it in entry.haystack } -> 3
                else -> return@mapNotNull null
            }
            entry to score
        }
            .sortedWith(compareBy<Pair<SettingsSearchEntry, Int>> { it.second }.thenBy { it.first.title })
            .take(40)
            .map { it.first }
    }
}
