package com.yuyan.imemodule.ui.fragment

import android.os.Bundle
import androidx.annotation.DrawableRes
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import androidx.navigation.fragment.findNavController
import androidx.preference.PreferenceGroup
import com.yuyan.imemodule.R
import com.yuyan.imemodule.ui.activity.SettingsMainAction
import com.yuyan.imemodule.ui.activity.SettingsMainEntries
import com.yuyan.imemodule.ui.activity.SettingsMainItem
import com.yuyan.imemodule.ui.activity.SettingsNavigator
import com.yuyan.imemodule.utils.InputMethodUtil
import com.yuyan.imemodule.utils.TestInputBoxPreference
import com.yuyan.imemodule.utils.addCategory
import com.yuyan.imemodule.utils.addPreference
import com.yuyan.imemodule.ui.fragment.base.CsPreferenceFragment

class ImeSettingsFragment : CsPreferenceFragment() {

    /** 竖屏在同一个导航里跳转；横屏双栏交给右栏打开 */
    private fun goTo(@IdRes destination: Int) {
        if (SettingsNavigator.navigateToDetail(destination)) return
        findNavController().navigate(destination)
    }

    private fun titleOf(item: SettingsMainItem): String =
        item.titleStr ?: item.titleRes?.let { getString(it) } ?: ""

    private fun summaryOf(item: SettingsMainItem): String? =
        item.summaryStr ?: item.summaryRes?.let { getString(it) }

    private fun PreferenceGroup.addDestinationPreference(
        @StringRes title: Int,
        summary: String? = null,
        @DrawableRes icon: Int,
        @IdRes destination: Int,
    ) {
        if (summary != null) {
            addPreference(title, summaryStr = summary, icon = icon) { goTo(destination) }
        } else {
            addPreference(title, icon = icon) { goTo(destination) }
        }
    }

    private fun PreferenceGroup.addDestinationPreference(
        title: String,
        summary: String? = null,
        @DrawableRes icon: Int,
        @IdRes destination: Int,
    ) {
        if (summary != null) {
            addPreference(title, summary = summary, icon = icon) { goTo(destination) }
        } else {
            addPreference(title, icon = icon) { goTo(destination) }
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            SettingsMainEntries.groups.forEach { group ->
                val categoryTitle = group.titleStr
                val categoryTitleRes = group.titleRes
                if (categoryTitle != null) {
                    addCategory(categoryTitle) { buildGroup(group) }
                } else if (categoryTitleRes != null) {
                    addCategory(categoryTitleRes) { buildGroup(group) }
                } else {
                    addCategory("") { buildGroup(group) }
                }
            }
            com.yuyan.imemodule.utils.CardPreferenceStyler.stylePreferenceScreen(this)
        }
    }

    private fun PreferenceGroup.buildGroup(group: com.yuyan.imemodule.ui.activity.SettingsMainGroup) {
        isIconSpaceReserved = false
        group.items.forEach { item ->
            val title = titleOf(item)
            val summary = summaryOf(item)
            when (item.action) {
                SettingsMainAction.TEST_INPUT_BOX -> addPreference(TestInputBoxPreference(requireContext()))
                SettingsMainAction.ENABLE_IME -> addPreference(
                    title,
                    summary = summary,
                    icon = item.iconRes,
                ) { InputMethodUtil.startSettingsActivity(requireContext()) }
                SettingsMainAction.PICK_IME -> addPreference(
                    title,
                    summary = summary,
                    icon = item.iconRes,
                ) { InputMethodUtil.showPicker() }
                null -> {
                    val destination = item.destinationId ?: return@forEach
                    addDestinationPreference(title, summary, item.iconRes, destination)
                }
            }
        }
    }
}
