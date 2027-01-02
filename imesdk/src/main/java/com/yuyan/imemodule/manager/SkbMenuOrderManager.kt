package com.yuyan.imemodule.manager

import com.yuyan.imemodule.data.menuSkbFunsPreset
import com.yuyan.imemodule.database.DataBaseKT
import com.yuyan.imemodule.database.dao.SkbFunDao
import com.yuyan.imemodule.database.entry.SkbFun
import com.yuyan.imemodule.entity.SkbFunItem
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.prefs.behavior.SkbMenuMode
import com.yuyan.imemodule.utils.thread.ThreadPoolUtils

/**
 * 键盘菜单顺序管理
 */
object SkbMenuOrderManager {

    private const val BAR_MENU = 1
    private const val SETTING_MENU = 0

    /** 数据库为空时的默认工具栏顺序：Tab 固定第一位 */
    private val DEFAULT_BAR_MENU_ORDER = listOf(
        SkbMenuMode.Tab,
        SkbMenuMode.SwitchKeyboard,
        SkbMenuMode.Emojicon,
        SkbMenuMode.ClipBoard,
        SkbMenuMode.VoiceInput,
    )

    @Volatile
    private var barMenuCache: MutableList<SkbFunItem>? = null

    fun barMenus(): MutableList<SkbFunItem> =
        barMenuCache?.toMutableList() ?: loadBarMenus().also { barMenuCache = it.toMutableList() }.toMutableList()

    private fun loadBarMenus(): MutableList<SkbFunItem> {
        val items = mutableListOf<SkbFunItem>()
        runCatching {
            DataBaseKT.instance.skbFunDao().getAllBarMenu().forEach { bean ->
                val mode = runCatching { SkbMenuMode.decode(bean.name) }.getOrNull()
                if (mode != null) {
                    menuSkbFunsPreset[mode]?.let(items::add)
                }
            }
        }
        if (items.isEmpty()) {
            items.addAll(DEFAULT_BAR_MENU_ORDER.mapNotNull { menuSkbFunsPreset[it] })
        }
        return items
    }

    fun invalidate() {
        barMenuCache = null
    }

    /**
     * 老用户升级时把「语音输入」补进候选栏工具栏（只补一次，用户之后手动移除不会再被加回来）。
     * 新装用户由数据库预置直接带上，这里不会改动任何顺序。
     */
    fun ensureDefaultBarMenus() {
        runCatching {
            val pref = AppPrefs.getInstance().internal.barMenuVoiceDefaultApplied
            if (pref.getValue()) return
            val item = menuSkbFunsPreset[SkbMenuMode.VoiceInput] ?: return
            val current = barMenuCache?.toMutableList() ?: loadBarMenus()
            if (current.none { it.skbMenuMode == SkbMenuMode.VoiceInput }) {
                // 紧跟在剪贴板之后，落在工具栏第 4 位；没有剪贴板时放到末尾
                val clipIndex = current.indexOfLast { it.skbMenuMode == SkbMenuMode.ClipBoard }
                val insertAt = if (clipIndex >= 0) (clipIndex + 1).coerceAtMost(current.size) else current.size
                current.add(insertAt, item)
                barMenuCache = current.toMutableList()
                writeBarOrder(current.map { it.skbMenuMode })
            }
            pref.setValue(true)
        }
    }

    /**
     * 老用户升级时把「Tab」补到工具栏第一位置，同时补上功能菜单里的 Tab 条目，
     * 让定制工具栏面板能显示/重新添加它（只补一次，用户手动移除后不会再被加回来）。
     * 新装用户由数据库预置直接带上，这里不会改动任何顺序。
     */
    fun ensureDefaultTabBarMenu() {
        runCatching {
            val pref = AppPrefs.getInstance().internal.barMenuTabDefaultApplied
            if (pref.getValue()) return
            val tabItem = menuSkbFunsPreset[SkbMenuMode.Tab] ?: return
            val current = barMenuCache?.toMutableList() ?: loadBarMenus()
            val ordered = current.filterNot { it.skbMenuMode == SkbMenuMode.Tab }.toMutableList().apply {
                add(0, tabItem)
            }
            if (ordered != current) {
                barMenuCache = ordered.toMutableList()
                writeBarOrder(ordered.map { it.skbMenuMode })
            }
            write { dao ->
                if (dao.getAllMenu().none { it.name == SkbMenuMode.Tab.name }) {
                    dao.insert(SkbFun(name = SkbMenuMode.Tab.name, isKeep = SETTING_MENU, position = dao.getAllMenu().size))
                }
            }
            pref.setValue(true)
        }
    }

    fun isInBarMenu(skbMenuMode: SkbMenuMode): Boolean =
        barMenus().any { it.skbMenuMode == skbMenuMode }

    fun addBarMenu(skbMenuMode: SkbMenuMode): Boolean {
        val item = menuSkbFunsPreset[skbMenuMode] ?: return false
        val current = barMenuCache ?: loadBarMenus().also { barMenuCache = it.toMutableList() }
        if (current.any { it.skbMenuMode == skbMenuMode }) return false
        current.add(item)
        writeBarOrder(current.map { it.skbMenuMode })
        return true
    }

    fun removeBarMenu(skbMenuMode: SkbMenuMode): Boolean {
        val current = barMenuCache ?: loadBarMenus().also { barMenuCache = it.toMutableList() }
        if (!current.removeAll { it.skbMenuMode == skbMenuMode }) return false
        writeBarOrder(current.map { it.skbMenuMode })
        return true
    }

    fun persistBarMenus(menus: List<SkbFunItem>) {
        barMenuCache = menus.toMutableList()
        writeBarOrder(menus.map { it.skbMenuMode })
    }

    fun persistSettingMenus(menus: List<SkbFunItem>) = persistOrder(menus.map { it.skbMenuMode }, SETTING_MENU)

    private fun writeBarOrder(order: List<SkbMenuMode>) {
        write { dao ->
            dao.deleteAllBarMenu()
            order.forEachIndexed { index, mode ->
                dao.insert(SkbFun(name = mode.name, isKeep = BAR_MENU, position = index))
            }
        }
    }

    private fun persistOrder(order: List<SkbMenuMode>, isKeep: Int) {
        write { dao ->
            order.forEachIndexed { index, mode ->
                // 用 REPLACE 语义写入：@Update 在行不存在时会静默失败（例如刚添加还没落盘就拖拽）
                dao.insert(SkbFun(name = mode.name, isKeep = isKeep, position = index))
            }
        }
    }

    private fun write(block: (SkbFunDao) -> Unit) {
        ThreadPoolUtils.executeSingleton {
            runCatching { block(DataBaseKT.instance.skbFunDao()) }
                .onFailure { invalidate() }
        }
    }
}
