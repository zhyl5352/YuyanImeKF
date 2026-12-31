
package com.yuyan.imemodule.data.theme

/** 内置主题：仅保留 Nord 亮色 / Nord 暗色两套。 */
object ThemePreset {

    val NordLight = Theme.Builtin(
        name = "NordLight",
        isDark = false,
        keyboardResources = 0x0,
        barColor = 0xffE5E9F0.toInt(),
        keyboardColor = 0xffECEFF4.toInt(),
        keyBackgroundColor = 0xfffbfbfc.toInt(),
        keyTextColor = 0xff2E3440.toInt(),
        accentKeyBackgroundColor = 0xff5E81AC.toInt(),
        accentKeyTextColor = 0xffECEFF4.toInt(),
        keyPressHighlightColor = 0x1f000000,
        popupBackgroundColor = 0xffE5E9F0.toInt(),
        functionKeyBackgroundColor = 0xffD8DEE9.toInt(),
        functionKeyPressHighlightColor = 0x1f000000,
        deleteSwipeHintBackgroundColor = 0xffD8DEE9.toInt(),
    )

    val NordDark = Theme.Builtin(
        name = "NordDark",
        isDark = true,
        keyboardResources = 0x0,
        barColor = 0xff434C5E.toInt(),
        keyboardColor = 0xff2E3440.toInt(),
        keyBackgroundColor = 0xff4C566A.toInt(),
        keyTextColor = 0xffECEFF4.toInt(),
        accentKeyBackgroundColor = 0xff88C0D0.toInt(),
        accentKeyTextColor = 0xff2E3440.toInt(),
        keyPressHighlightColor = 0x33ffffff,
        popupBackgroundColor = 0xff434C5E.toInt(),
        functionKeyBackgroundColor = 0xff4C566A.toInt(),
        functionKeyPressHighlightColor = 0x1fffffff,
        deleteSwipeHintBackgroundColor = 0xff4C566A.toInt(),
    )
}
