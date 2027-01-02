package com.yuyan.imemodule.service

import android.os.SystemClock
import com.yuyan.inputmethod.core.CandidateListItem

/** 候选动作类别：显示列表与动作列表一一平行，点选不再靠文本标记或下标偏移反推 */
enum class CandidateActionKind {
    /** Rime 引擎候选（含 14 键注入候选与导入词库候选），按 targetIndex 交给 RimeEngine.selectCandidate */
    RIME,
    /** 中英混输英文词，整串编码归该词直接上屏 */
    ENGLISH,
    /** 英文直输模式下的单词补全：字母已实时写入正文，点选时替换光标前 replaceLength 个字母 */
    ENGLISH_DIRECT,
    /** 邮箱域名补齐 */
    EMAIL,
    /** 用户扩展词库/符号等直接上屏词，不进引擎 */
    DIRECT_TEXT,
    /** 联想候选，按 targetIndex 走原有 RimeEngine.selectCandidate 路径（与旧版联想上屏行为一致） */
    ASSOCIATE,
}

/** 某一条展示候选真正对应的动作；targetIndex 仅在 RIME / ASSOCIATE 时有意义，replaceLength 仅在 ENGLISH_DIRECT 时有意义 */
data class CandidateAction(
    val kind: CandidateActionKind,
    val targetIndex: Int = -1,
    val text: String,
    val comment: String = "",
    val replaceLength: Int = 0,
)

/**
 * 候选点选守卫：给候选帧加版本号与 ACTION_DOWN 快照，避免按下与抬手之间候选被刷新时误上屏别的词。
 *
 * 不引入任何异步等待或定时器：所有判定都是内存状态比对，保持按键到候选的零停顿链路。
 */
object CandidateSelectionGuard {
    /** 候选帧版本号：每次发布真正不同的候选帧 +1 */
    var revision: Long = 0L
        private set

    /** 当前展示帧及其平行动作 */
    var displayed: List<CandidateListItem> = emptyList()
        private set
    var actions: List<CandidateAction> = emptyList()
        private set

    /** 当前帧首次展示时刻（uptimeMillis），用于判定用户是否已看清这一帧 */
    private var displayedAtMs: Long = 0L

    /** 候选已稳定展示超过该时长后，按下时视为"已看清" */
    private const val CLEARLY_VISIBLE_MS = 250L

    data class CandidatePressSnapshot(
        val revision: Long,
        val displayIndex: Int,
        val item: CandidateListItem,
        val action: CandidateAction?,
        val frameVisibleMs: Long,
        val pressedAtMs: Long,
    )

    /** ACTION_DOWN 锁定的快照；抬起、取消或新帧到来后按规则消费 */
    var pressSnapshot: CandidatePressSnapshot? = null

    /** 发布新候选帧；内容与动作都没变时不递增 revision，避免打断正在进行的点选 */
    fun publish(list: List<CandidateListItem>, frameActions: List<CandidateAction>) {
        val unchanged = list.size == displayed.size &&
            frameActions.size == actions.size &&
            list.indices.all { i ->
                displayed[i].text == list[i].text &&
                    displayed[i].comment == list[i].comment &&
                    frameActions[i] == actions.getOrNull(i)
            }
        if (unchanged) return
        revision++
        displayed = list
        actions = frameActions
        displayedAtMs = SystemClock.uptimeMillis()
    }

    /** ACTION_DOWN 时锁定按下瞬间看到的那一帧与那一条候选 */
    fun onPress(displayIndex: Int) {
        val item = displayed.getOrNull(displayIndex)
        if (item == null) {
            pressSnapshot = null
            return
        }
        val now = SystemClock.uptimeMillis()
        pressSnapshot = CandidatePressSnapshot(
            revision = revision,
            displayIndex = displayIndex,
            item = item.copy(),
            action = actions.getOrNull(displayIndex),
            frameVisibleMs = now - displayedAtMs,
            pressedAtMs = now,
        )
    }

    fun onCancel() {
        pressSnapshot = null
    }

    /**
     * 抬手/点击时解析最终动作。
     *
     * - 无按下快照（空格/数字键选词）：直接取当前帧动作；
     * - 帧未变：直接取当前帧动作；
     * - 跨帧且按下时已看清（≥250ms）：按按下那一帧的语义，用 (text, comment) 在当前帧唯一定位；
     *   定位不到或有歧义则放弃本次点选，绝不误上屏别的词；
     * - 跨帧但按下时这一帧刚出现、用户来不及看清：按抬手时的当前帧解析。
     */
    fun resolveOnRelease(displayIndex: Int): CandidateAction? {
        val snapshot = pressSnapshot
        pressSnapshot = null
        if (snapshot == null || displayIndex != snapshot.displayIndex) {
            return actions.getOrNull(displayIndex)
        }
        if (snapshot.revision == revision || snapshot.frameVisibleMs < CLEARLY_VISIBLE_MS) {
            return actions.getOrNull(displayIndex) ?: snapshot.action
        }
        var foundIndex = -1
        var matches = 0
        for (i in displayed.indices) {
            if (displayed[i].text == snapshot.item.text && displayed[i].comment == snapshot.item.comment) {
                foundIndex = i
                matches++
                if (matches > 1) return null
            }
        }
        return if (matches == 1) actions.getOrNull(foundIndex) else null
    }
}
