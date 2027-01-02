package com.yuyan.imemodule.service

import androidx.lifecycle.MutableLiveData
import com.yuyan.imemodule.manager.InputModeSwitcher
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.prefs.behavior.ChineseCharFilterMode
import com.yuyan.inputmethod.RimeEngine
import com.yuyan.inputmethod.core.CandidateListItem
import com.yuyan.inputmethod.core.Rime
import com.yuyan.inputmethod.util.Pinyin14Decoder

/**
 * 词库解码操作对象
 */
object DictDecoder {

    var activeCandidate = 0  //当前显示候选词位置
    var activeCandidateBar = 0  //当前显示候选词位置
    // 候选词列表
    val candidatesLiveData = MutableLiveData<List<CandidateListItem>>()
    // 是否是联想词
    var isAssociate = false
    var justCommittedAssociateWord = false // 记录是否刚提交了联想词
    var sessionCommittedText: String = "" // 记录当前会话中已分步上屏的文本

    val candidates: List<CandidateListItem>
        get() = candidatesLiveData.value ?: emptyList()

    val candidateSize: Int
        get() = candidates.size

    /** 14 键拼音的 preedit 是 A~N 键码串，显示层必须换成键面字母组 + 推断发音 */
    private val is14KeyLayout: Boolean
        get() = InputModeSwitcher.skbLayout == InputModeSwitcher.MASK_SKB_LAYOUT_14KEY

    val composingStrForDisplay: String
        get() {
            val comp = if (isEnglishDirectMode) {
                englishDirectPrefix
            } else if (is14KeyLayout) {
                Pinyin14Decoder.displayComposition(Pinyin14Decoder.currentKeys())
            } else {
                restorePreeditOrder(RimeEngine.showComposition)
            }
            if (activeStrokeFilterSequence.isEmpty()) return comp
            val strokeDisplay = activeStrokeFilterSequence.joinToString("") {
                CharFirstStrokeMap.getLabelByCode(it)
            }
            return if (comp.isBlank()) strokeDisplay else "$comp $strokeDisplay"
        }

    /**
     * 还原拼音编码的显示顺序。
     *
     * 引擎的 preedit 在遇到分词符时会重新分段，把 `'` 挪到音节段前面、并丢掉后段的字母
     * （例如 `q'e` 被显示成 `'q`）。这里以引擎的原始键入序列为准，一旦发现字母序列与
     * preedit 不一致，就按键入顺序重建显示串，其余情况原样返回（保留九键/全键的空格分段）。
     */
    private fun restorePreeditOrder(preedit: String): String {
        if (preedit.isEmpty()) return preedit
        // 双拼的显示串是一两个键位展开出来的完整拼音，字母数天生和键入串不同，重排只会把它还原成键位串
        if (RimeEngine.isDoublePinYinSchema) return preedit
        // 9 宫的 showComposition 已由 getT9Composition 还原成拼音；这里若再以
        // rawComposition（键码串）为准重建，会把刚还原的拼音打回一串键码字母。
        if (Rime.getCurrentRimeSchema() == com.yuyan.imemodule.application.CustomConstant.SCHEMA_ZH_T9) return preedit
        val raw = RimeEngine.rawComposition
        if (raw.isEmpty()) return preedit
        val preeditLetters = preedit.lowercase().filter { it in 'a'..'z' }
        val rawLetters = raw.lowercase().filter { it in 'a'..'z' }
        if (preeditLetters.isEmpty() || preeditLetters == rawLetters) return preedit
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when {
                ch in 'a'..'z' || ch in 'A'..'Z' -> sb.append(ch.lowercaseChar())
                ch == '\'' || ch == ' ' -> if (sb.isNotEmpty() && sb.last() != '\'') sb.append('\'')
            }
        }
        return sb.toString().trim('\'').ifEmpty { preedit }
    }

    val composingStrForCommit: String
        get() {
            val preCommit = RimeEngine.preCommitText
            if (preCommit.isNotBlank()) return preCommit
            val comp = RimeEngine.showComposition.ifBlank { RimeEngine.uncommittedComposition }
            return comp.replace("'", "").trim()
        }

    val uncommittedComposition: String
        get() = RimeEngine.uncommittedComposition

    val prefixs: Array<String>
        get() = if (is14KeyLayout) {
            // 14 键拼音：不再显示引擎按 A~N 键码切出的分段，改为全拼规则推断出的备选发音
            Pinyin14Decoder.currentResults().toTypedArray()
        } else {
            RimeEngine.getPrefixs()
        }

    fun getCandidate(index: Int): CandidateListItem? {
        return candidates.getOrNull(index)
    }

    val nextPageCandidates: Array<CandidateListItem>
        get() = RimeEngine.getNextPageCandidates()

    fun cacheCandidates(list: Array<CandidateListItem> = emptyArray(), associate: Boolean = false): List<CandidateListItem> {
        if (list.isNotEmpty()) {
            isAssociate = associate
            updateCandidatesValue(list.toList())
        }
        return candidates
    }

    fun inputAction() {}
    fun selectPrefix() {}
    fun deleteAction() {}
    fun getAssociateWord() {}

    /** ACTION_DOWN 时锁定按下瞬间看到的候选帧与位置 */
    fun onCandidatePress(displayIndex: Int) = CandidateSelectionGuard.onPress(displayIndex)

    /** 点选被取消（滑动/长按）时丢弃按下快照 */
    fun onCandidateCancel() = CandidateSelectionGuard.onCancel()

    /**
     * 抬手/点击时按按下快照与 revision 门禁解析最终动作。
     * 返回 null 表示候选在按下到抬手之间换了且无法唯一定位，本次点选应放弃而非误上屏。
     */
    fun resolveCandidateAction(displayIndex: Int): CandidateAction? =
        CandidateSelectionGuard.resolveOnRelease(displayIndex)

    /**
     * 发布新候选帧：同步更新展示列表、平行动作与 revision。
     * 未显式给动作时按当前模式推断，保证任何刷新路径都不会出现"列表变了、动作没跟上"。
     */
    private fun updateCandidatesValue(
        list: List<CandidateListItem>,
        frameActions: List<CandidateAction>? = null
    ) {
        val actions = if (frameActions != null && frameActions.size == list.size) {
            frameActions
        } else {
            defaultActionsFor(list)
        }
        CandidateSelectionGuard.publish(list, actions)
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            candidatesLiveData.value = list
        } else {
            candidatesLiveData.postValue(list)
        }
    }

    private fun defaultActionsFor(list: List<CandidateListItem>): List<CandidateAction> {
        if (isEnglishDirectMode && englishDirectPrefix.isNotEmpty()) {
            return list.map {
                CandidateAction(CandidateActionKind.ENGLISH_DIRECT, -1, it.text, it.comment, englishDirectPrefix.length)
            }
        }
        val base = baseActionsFor(list)
        if (isEmailSuggesting) {
            return list.mapIndexed { i, item ->
                if (currentEmailItems.any { it.text == item.text }) {
                    CandidateAction(CandidateActionKind.EMAIL, -1, item.text, item.comment)
                } else {
                    base.getOrElse(i) { CandidateAction(CandidateActionKind.DIRECT_TEXT, i, item.text, item.comment) }
                }
            }
        }
        if (isAssociate) {
            return base.mapIndexed { i, action ->
                CandidateAction(
                    kind = CandidateActionKind.ASSOCIATE,
                    targetIndex = if (action.targetIndex >= 0) action.targetIndex else i,
                    text = action.text,
                    comment = action.comment,
                )
            }
        }
        return base
    }

    /**
     * 把展示候选映射为平行动作，targetIndex 取 RimeEngine.showCandidates 里的真实下标。
     *
     * 展示列表可能已被笔画筛选、生僻字筛选裁掉过若干项，展示位置不能直接当引擎下标；
     * 这里按 (text, comment) 顺序消费引擎候选回填。找不到对应项（如纯编码占位候选）才退回展示下标。
     */
    private fun baseActionsFor(base: List<CandidateListItem>): List<CandidateAction> {
        val engine = RimeEngine.showCandidates
        val used = BooleanArray(engine.size)
        return base.mapIndexed { displayIndex, item ->
            if (item.comment == USER_DICT_COMMENT) {
                CandidateAction(CandidateActionKind.DIRECT_TEXT, displayIndex, item.text, item.comment)
            } else {
                val engineIndex = matchEngineIndex(engine, used, item)
                CandidateAction(
                    kind = CandidateActionKind.RIME,
                    targetIndex = if (engineIndex >= 0) engineIndex else displayIndex,
                    text = item.text,
                    comment = item.comment,
                )
            }
        }
    }

    private fun matchEngineIndex(engine: List<CandidateListItem>, used: BooleanArray, item: CandidateListItem): Int {
        for (i in engine.indices) {
            if (!used[i] && engine[i].text == item.text && engine[i].comment == item.comment) {
                used[i] = true
                return i
            }
        }
        for (i in engine.indices) {
            if (!used[i] && engine[i].text == item.text) {
                used[i] = true
                return i
            }
        }
        return -1
    }

    /**
     * 候选栏位置 → RimeEngine.showCandidates 里的真实位置。
     *
     * 候选栏展示前可能被笔画筛选、生僻字筛选过滤过，位置不能直接当引擎下标用，
     * 这里按词面文本回查，供"长按删除用户词"定位到正确的引擎候选。
     */
    fun indexInRimeCandidates(position: Int): Int {
        val item = getCandidate(position) ?: return -1
        return RimeEngine.showCandidates.indexOfFirst { it.text == item.text }
    }

    // 连续笔画筛选序列 (手心输入法模式)
    val activeStrokeFilterSequence = ArrayList<Int>()
    val activeStrokeFilter: Int
        get() = activeStrokeFilterSequence.lastOrNull() ?: 0

    /** 首笔画筛选是否处于激活态 */
    val isStrokeFilterActive: Boolean
        get() = activeStrokeFilterSequence.isNotEmpty()

    /**
     * 顶栏是否应展示首笔画筛选按钮（替代 5 个快捷标点）。
     * 中文拼音编码态下只要有候选（或已在筛选）就展示，否则用户无从点第一笔；
     * 候选全部选完编码清空、进入联想/邮箱/英文态后立即恢复标点条，不再遮盖标点影响后续输入。
     */
    val shouldShowStrokeBar: Boolean
        get() = !isAssociate && !isEmailSuggesting && !InputModeSwitcher.isEnglish &&
            RimeEngine.showComposition.isNotBlank() &&
            (isStrokeFilterActive || RimeEngine.showCandidates.isNotEmpty())

    /** 英文直输模式：字母已经逐个写入正文，候选栏只提示光标前这段字母对应的可能单词 */
    val isEnglishDirectMode: Boolean
        get() = InputModeSwitcher.isEnglish

    /** 光标前正在输入的英文单词（小写）；同时供候选栏区分「输入中」与「联想词」 */
    var englishDirectPrefix: String = ""
        private set

    /** 英文直输：根据已写入正文的字母前缀刷新单词补全候选 */
    fun updateEnglishDirectCandidates(typedPrefix: String) {
        val prefix = typedPrefix.takeLast(32).lowercase()
        englishDirectPrefix = prefix
        // 邮箱联想期间（@ 之后）继续按已输入前缀过滤域名，不被单词补全覆盖
        if (isEmailSuggesting) {
            currentEmailItems = matchedEmailCandidates(prefix)
            isEmailSuggesting = currentEmailItems.isNotEmpty()
            isAssociate = false
            updateCandidatesValue(currentEmailItems, emailActions(currentEmailItems))
            return
        }
        if (prefix.length < 2) {
            updateCandidatesValue(emptyList(), emptyList())
            return
        }
        val userWords = EnglishWordStore.prefixMatches(prefix).filter { it != prefix }.take(3)
        val dictWords = EnglishCandidatePredictor.predictByPrefix(prefix, 8)
            .filter { word -> word !in userWords }
            .take((6 - userWords.size).coerceAtLeast(0))
        val words = userWords + dictWords
        val items = words.map { CandidateListItem("", it) }
        val actions = words.map {
            CandidateAction(CandidateActionKind.ENGLISH_DIRECT, -1, it, replaceLength = prefix.length)
        }
        isAssociate = false
        activeCandidate = 0
        activeCandidateBar = 0
        updateCandidatesValue(items, actions)
    }

    /** 英文直输候选点选：返回 (需替换掉的光标前字母数, 完整单词) */
    fun takeEnglishDirectCandidate(action: CandidateAction): Pair<Int, String>? {
        if (action.kind != CandidateActionKind.ENGLISH_DIRECT) return null
        val replaceLength = action.replaceLength.coerceAtLeast(0)
        englishDirectPrefix = ""
        updateCandidatesValue(emptyList(), emptyList())
        return replaceLength to action.text
    }

    /** 英文直输：分隔符/切布局/失焦时清掉候选提示，正文里的字母原样保留 */
    fun clearEnglishDirectCandidates() {
        englishDirectPrefix = ""
        if (CandidateSelectionGuard.displayed.isNotEmpty()) {
            updateCandidatesValue(emptyList(), emptyList())
        }
    }

    /** 邮箱后缀联想：输入 @ 后给出常用邮箱域名，点选直接补齐 */
    var isEmailSuggesting = false
        private set

    private val emailDomains = listOf(
        "qq.com", "163.com", "126.com", "gmail.com", "outlook.com", "foxmail.com",
        "sina.com", "139.com", "189.cn", "aliyun.com", "icloud.com", "hotmail.com",
        "yeah.net", "sohu.com", "yahoo.com", "live.com", "msn.com", "protonmail.com",
        "googlemail.com", "me.com"
    )

    private const val EMAIL_MAX_CANDIDATES = 6

    /** 中英混输英文候选的默认候选栏位置：第 3 个（下标 2），中文候选可信时才用它 */
    private const val ENGLISH_SLOT_INDEX = 2

    /** 中英混输每轮最多补几条英文词，避免占满候选栏 */
    private const val ENGLISH_MAX_CANDIDATES = 2

    /** 17 键单键时，这一键在长按弹窗里的字母要全给出来（CM 一格就 4 个），不按两条截断 */
    private const val ENGLISH_SINGLE_KEY_CANDIDATES = 8

    /** 用户扩展词库 / 符号候选的引擎 comment 标记（生僻字、笔画过滤需要豁免） */
    private const val USER_DICT_COMMENT = "📋"

    /** 当前这一轮列出来的域名候选（用于判断点中的是不是域名） */
    private var currentEmailItems: List<CandidateListItem> = emptyList()

    /** 上屏了 @ 后进入邮箱联想 */
    fun enterEmailSuggest() {
        isEmailSuggesting = true
        currentEmailItems = emailDomains.take(EMAIL_MAX_CANDIDATES).map { CandidateListItem("", it) }
        isAssociate = false
        activeCandidate = 0
        activeCandidateBar = 0
        updateCandidatesValue(currentEmailItems, emailActions(currentEmailItems))
    }

    fun exitEmailSuggest() {
        if (!isEmailSuggesting) return
        isEmailSuggesting = false
        currentEmailItems = emptyList()
        updateCandidatesValue(emptyList(), emptyList())
    }

    private fun emailActions(items: List<CandidateListItem>): List<CandidateAction> =
        items.map { CandidateAction(CandidateActionKind.EMAIL, -1, it.text, it.comment) }

    /**
     * 邮箱联想：按已经打出的前缀过滤域名，追加在正常候选后面。
     * 正常候选（拼音/英文/数字）一个都不动，所以「接着打字」和「点域名」可以并存。
     */
    private fun matchedEmailCandidates(rawPrefix: String): List<CandidateListItem> {
        val prefix = rawPrefix.lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' }
        return emailDomains.asSequence()
            .filter { it.startsWith(prefix) }
            .take(EMAIL_MAX_CANDIDATES)
            .map { CandidateListItem("", it) }
            .toList()
    }

    /** 联想期间上屏的单个字母不打断联想（英文模式下字母是直接上屏的） */
    fun keepsEmailSuggest(text: String): Boolean =
        isEmailSuggesting && text.length == 1 &&
            (text[0].isLetterOrDigit() || text[0] == '.' || text[0] == '-' || text[0] == '_')

    /** 域名联想候选动作：取出域名并结束联想 */
    fun takeEmailCandidate(action: CandidateAction): String? {
        if (action.kind != CandidateActionKind.EMAIL || !isEmailSuggesting) return null
        isEmailSuggesting = false
        currentEmailItems = emptyList()
        englishDirectPrefix = ""
        // 丢掉可能残留的英文 composition，随后由调用方上屏完整域名
        RimeEngine.reset()
        updateCandidatesValue(emptyList(), emptyList())
        return action.text
    }

    /** 中英混输：这一轮列出来的 9 键 / 乱序 17 键英文候选 */
    private var currentEnglishItems: List<CandidateListItem> = emptyList()

    /** 其中属于用户自造英文词的那部分：它们要压在中文候选前面，永远排第一 */
    private var currentUserEnglishItems: List<CandidateListItem> = emptyList()

    /**
     * 中英混输：当前键位编码能对上的英文单词。
     *
     * 9 键 / 乱序 17 键送给引擎的编码本身就是键位字母串，英文单词逐字母映射后落在同一串上，
     * 所以这里拿原始编码直接查英文词表即可（拼音全键不走这条路，引擎自己的 echo 就是单词）。
     * 开关沿用「输入设置 → 中英混输」，之前只对拼音全键生效，现在一并覆盖 9 键与乱序 17 键。
     *
     * 用户自造词（用户词库 → 英文自造词）优先于内置词表，且排在最前面。
     */
    private fun buildEnglishCandidates(): List<CandidateListItem> {
        val layout = InputModeSwitcher.skbLayout
        // 英文键盘（26 键拼写模式）：引擎的英文候选只来自内置词表，用户自造词得自己补进去，
        // 敲 kuan 就要先出 kuangru，和 9 键 / 乱序 17 键补全完全一致。
        if (layout == InputModeSwitcher.MASK_SKB_LAYOUT_QWERTY_ABC) {
            // 关掉「英文候选」时是纯直输：字母逐个直接上屏，没有组合串，也就没有候选栏可以插
            if (!AppPrefs.getInstance().input.abcSearchEnglishCell.getValue()) {
                currentUserEnglishItems = emptyList()
                return emptyList()
            }
            val letters = RimeEngine.rawComposition.filter { it in 'a'..'z' || it in 'A'..'Z' }
            if (letters.isBlank()) {
                currentUserEnglishItems = emptyList()
                return emptyList()
            }
            val items = EnglishWordStore.prefixMatches(letters)
                .take(ENGLISH_MAX_CANDIDATES)
                .map { CandidateListItem("", it) }
            currentUserEnglishItems = items
            return items
        }
        if (!AppPrefs.getInstance().input.cnEnInput.getValue()) {
            currentUserEnglishItems = emptyList()
            return emptyList()
        }
        val isT9 = layout == InputModeSwitcher.MASK_SKB_LAYOUT_T9_PINYIN
        val isLx17 = layout == InputModeSwitcher.MASK_SKB_LAYOUT_LX17
        if (!isT9 && !isLx17) {
            currentUserEnglishItems = emptyList()
            return emptyList()
        }
        val code = RimeEngine.rawComposition
        if (code.isBlank()) {
            currentUserEnglishItems = emptyList()
            return emptyList()
        }
        val englishLimit = if (!isT9 && code.length == 1) ENGLISH_SINGLE_KEY_CANDIDATES else ENGLISH_MAX_CANDIDATES
        val userItems = EnglishCandidatePredictor.predictUserWords(code, isT9)
            .take(englishLimit)
            .map { CandidateListItem("", it) }
        currentUserEnglishItems = userItems
        EnglishCandidatePredictor.preload()
        val dictItems = EnglishCandidatePredictor.predict(code, isT9)
            .asSequence()
            .filter { word -> userItems.none { it.text.equals(word, ignoreCase = true) } }
            .take(englishLimit)
            .map { CandidateListItem("", it) }
            .toList()
        return userItems + dictItems
    }

    /**
     * 中英混输：英文候选该插在第几位。
     *
     * 固定第三位会让「和来信 / 何来」「啥下批内」这类逐音节硬拼出来的生造词压在 hello、shopping 前面，
     * 所以改成看首个中文候选的成色：
     * - 三字及以上的多字组合，绝大多数是引擎按音节拼接的，不像是真词 → 英文排第一；
     * - 单字、双字更像词典里真实存在的词（词频通常不低）→ 中文留在前面，英文仍插第三位；
     * - 首个候选里混了生僻字 → 同样不可信，英文排第一；
     * - 一个中文候选都没有（只有拼写串）→ 英文直接排第一。
     */
    private fun englishInsertIndex(base: List<CandidateListItem>): Int {
        val first = base.firstOrNull() ?: return 0
        val text = first.text
        if (text.isEmpty()) return 0
        // 用户扩展词库/自造词：用户自己的词优先，英文照旧往后放
        if (first.comment == USER_DICT_COMMENT) return minOf(ENGLISH_SLOT_INDEX, base.size)
        val chineseChars = text.filter { isChineseChar(it.code) }
        // 没有汉字（纯拼写串、数字、符号），中文这一侧没有可比较的候选
        if (chineseChars.isEmpty()) return 0
        if (chineseChars.length >= 3) return 0
        val hasRare = chineseChars.any { !CharFirstStrokeMap.isLevel1And2Char(it) }
        return if (hasRare) 0 else minOf(ENGLISH_SLOT_INDEX, base.size)
    }

    private fun englishActions(items: List<CandidateListItem>): List<CandidateAction> =
        items.map { CandidateAction(CandidateActionKind.ENGLISH, -1, it.text, it.comment) }

    /**
     * 英文候选合并：用户自造词直接压在最前面，内置词表词仍按 [englishInsertIndex] 定的位置插。
     * 返回与展示列表严格平行的 (候选, 动作) 二元组，点选不再靠 "🔤" 标记与下标偏移反推。
     */
    private fun mergeEnglishCandidates(
        base: List<CandidateListItem>,
        english: List<CandidateListItem>
    ): Pair<List<CandidateListItem>, List<CandidateAction>> {
        fun baseActionsOf(): List<CandidateAction> = baseActionsFor(base)
        if (english.isEmpty()) return base to baseActionsOf()
        val existing = HashSet<String>(base.size)
        for (item in base) existing.add(item.text.lowercase())
        val userTexts = currentUserEnglishItems.mapTo(HashSet()) { it.text.lowercase() }
        val userItems = english.filter {
            val text = it.text.lowercase()
            text in userTexts && text !in existing
        }
        val dictItems = english.filter {
            val text = it.text.lowercase()
            text !in userTexts && text !in existing
        }
        if (userItems.isEmpty() && dictItems.isEmpty()) return base to baseActionsOf()
        val baseActions = baseActionsOf()
        val userActions = englishActions(userItems)
        val dictActions = englishActions(dictItems)
        if (dictItems.isEmpty()) {
            val list = ArrayList<CandidateListItem>(base.size + userItems.size)
            val actions = ArrayList<CandidateAction>(base.size + userItems.size)
            list.addAll(userItems)
            actions.addAll(userActions)
            list.addAll(base)
            actions.addAll(baseActions)
            return list to actions
        }
        val insertAt = englishInsertIndex(base)
        val list = ArrayList<CandidateListItem>(base.size + userItems.size + dictItems.size)
        val actions = ArrayList<CandidateAction>(base.size + userItems.size + dictItems.size)
        list.addAll(userItems)
        actions.addAll(userActions)
        list.addAll(base.subList(0, insertAt))
        actions.addAll(baseActions.subList(0, insertAt))
        list.addAll(dictItems)
        actions.addAll(dictActions)
        list.addAll(base.subList(insertAt, base.size))
        actions.addAll(baseActions.subList(insertAt, base.size))
        return list to actions
    }

    /** 英文候选动作：整串编码都归这个英文词，清掉不再让引擎残留拼音，随后由调用方上屏 */
    fun takeEnglishCandidate(action: CandidateAction): String? {
        if (action.kind != CandidateActionKind.ENGLISH) return null
        currentEnglishItems = emptyList()
        RimeEngine.reset()
        updateCandidatesValue(emptyList(), emptyList())
        return action.text
    }

    /**
     * 重置候选词
     */
    fun reset() {
        isEmailSuggesting = false
        isAssociate = false
        currentEnglishItems = emptyList()
        currentUserEnglishItems = emptyList()
        justCommittedAssociateWord = false
        sessionCommittedText = ""
        englishDirectPrefix = ""
        activeCandidate = 0
        activeCandidateBar = 0
        activeStrokeFilterSequence.clear()
        Pinyin14Decoder.clearSelection()
        RimeEngine.reset()
        updateCandidatesValue(emptyList())
    }

    /**
     * 追加笔画筛选（连续点选）
     */
    fun appendStrokeFilter(strokeCode: Int) {
        activeStrokeFilterSequence.add(strokeCode)
        activeCandidate = 0
        activeCandidateBar = 0
        applyStrokeFilter()
    }

    /**
     * 退格键在笔画筛选态下按下时直接退出并取消整个首笔画筛选（不逐笔回退，也不动拼音与正文）。
     * @return 如果此前正处于笔画筛选则返回 true，表示本次退格已被消费
     */
    fun popStrokeFilter(): Boolean {
        if (activeStrokeFilterSequence.isEmpty()) return false
        clearStrokeFilter()
        return true
    }

    /** 清空笔画筛选并恢复未筛选候选（拼音编码仍在时顶栏继续显示笔画键，编码结束后才退回标点） */
    fun clearStrokeFilter() {
        if (activeStrokeFilterSequence.isEmpty()) return
        activeStrokeFilterSequence.clear()
        activeCandidate = 0
        activeCandidateBar = 0
        applyStrokeFilter()
    }

    private fun applyStrokeFilter() {
        var filtered = filterCandidatesByStrokeSequence(RimeEngine.showCandidates, activeStrokeFilterSequence)
        filtered = filterRareCandidates(filtered)
        updateCandidatesValue(filtered)
    }

    private fun isChineseChar(code: Int): Boolean {
        return (code in 0x4E00..0x9FFF) || (code in 0x3400..0x4DBF) || (code in 0xF900..0xFAFF) || (code in 0x20000..0x323AF)
    }

    /**
     * 根据规范汉字过滤模式 (全部字库 / 一二三级 8105字 / 一二级 6500字 / 一级 3500字) 过滤生僻字
     * 注意：用户自造词 / 导入扩展词库词条 (comment == "📋") 必须 100% 豁免保留，绝不强行裁切！
     */
    fun filterRareCandidates(list: List<CandidateListItem>): List<CandidateListItem> {
        val mode = AppPrefs.getInstance().input.chineseCharFilterMode.getValue()
        if (mode == ChineseCharFilterMode.ALL || list.isEmpty()) return list

        val size = list.size
        val filtered = ArrayList<CandidateListItem>(size)
        for (i in 0 until size) {
            val item = list[i]
            // 用户扩展词库/自造词标志，必须 100% 保留！
            if (item.comment == USER_DICT_COMMENT) {
                filtered.add(item)
                continue
            }
            val text = item.text
            var hasRare = false
            var idx = 0
            val len = text.length
            while (idx < len) {
                val codePoint = text.codePointAt(idx)
                val ch = text[idx]
                val isRare = when (mode) {
                    ChineseCharFilterMode.LEVEL_1 -> !CharFirstStrokeMap.isLevel1Char(ch)
                    ChineseCharFilterMode.LEVEL_1_2 -> !CharFirstStrokeMap.isLevel1And2Char(ch)
                    ChineseCharFilterMode.LEVEL_1_2_3 -> !CharFirstStrokeMap.isLevel123Char(ch)
                    else -> false
                }
                if (isChineseChar(codePoint) && isRare) {
                    hasRare = true
                    break
                }
                idx += Character.charCount(codePoint)
            }
            if (!hasRare) {
                filtered.add(item)
            }
        }
        return filtered
    }

    /**
     * 根据连续笔画序列（对应短语中每个汉字的首笔）对候选词列表过滤
     * 规则：第 i 个笔画(1..5) 对应匹配候选词中第 i 个汉字的首笔；允许单字/短候选词匹配其对应前缀笔画
     */
    private fun filterCandidatesByStrokeSequence(list: List<CandidateListItem>, strokes: List<Int>): List<CandidateListItem> {
        if (strokes.isEmpty() || list.isEmpty()) return list

        val strokeCount = strokes.size
        val filtered = ArrayList<CandidateListItem>(list.size)

        for (item in list) {
            if (item.comment == USER_DICT_COMMENT) {
                filtered.add(item)
                continue
            }
            val text = item.text
            if (text.isEmpty()) {
                continue
            }
            val checkLen = minOf(text.length, strokeCount)
            var matches = true
            for (i in 0 until checkLen) {
                val strokeCode = strokes[i]
                if (strokeCode <= 0) continue
                // 扩展区汉字是代理对，按 Char 取到的半个字不参与判断
                if (Character.isHighSurrogate(text[i]) || Character.isLowSurrogate(text[i])) continue
                val mask = CharFirstStrokeMap.getFirstStrokeMask(text[i])
                // 两套表都查不到的字放行，不因缺数据误杀
                if (mask != 0 && (mask and (1 shl (strokeCode - 1))) == 0) {
                    matches = false
                    break
                }
            }
            if (matches) {
                filtered.add(item)
            }
        }
        return filtered
    }

    val isCandidatesEmpty: Boolean
        get() = (candidatesLiveData.value?.size ?: 0) == 0

    val candidatesCount: Int
        get() = candidatesLiveData.value?.size ?: 0

    /**
     * 选择候选词并提交到输入框。
     * 直接按平行动作里的 targetIndex 分派，不再按文本回查引擎下标、也不再统计 "🔤" 反算 englishOffset。
     */
    fun chooseDecodingCandidate(action: CandidateAction): String {
        if (action.kind != CandidateActionKind.RIME && action.kind != CandidateActionKind.ASSOCIATE) return ""
        val targetIndex = action.targetIndex
        if (targetIndex < 0) return ""
        var candidate = ""
        val wasAssociate = isAssociate || action.kind == CandidateActionKind.ASSOCIATE
        val clickedText = action.text

        RimeEngine.selectCandidate(targetIndex)
        val newCandidates = RimeEngine.showCandidates

        // 选择候选词后更新笔画筛选：候选全部选完（拼音编码完结 / 引擎已无候选）则自动退出筛选，
        // 让顶栏恢复标点；若尚有剩余未上屏拼音，则按已选字数顺延消费对应的笔画数。
        if (activeStrokeFilterSequence.isNotEmpty()) {
            if (RimeEngine.showComposition.isBlank() || newCandidates.isEmpty()) {
                activeStrokeFilterSequence.clear()
                activeCandidate = 0
                activeCandidateBar = 0
            } else {
                val consumedCount = clickedText.length.coerceAtMost(activeStrokeFilterSequence.size)
                repeat(consumedCount) {
                    if (activeStrokeFilterSequence.isNotEmpty()) {
                        activeStrokeFilterSequence.removeAt(0)
                    }
                }
                if (activeStrokeFilterSequence.isEmpty()) {
                    activeCandidate = 0
                    activeCandidateBar = 0
                }
            }
        }
        val fullCommit = RimeEngine.preCommitText.ifEmpty { clickedText }
        val incrementalCommit = if (sessionCommittedText.isNotEmpty() && fullCommit.startsWith(sessionCommittedText)) {
            fullCommit.substring(sessionCommittedText.length)
        } else {
            fullCommit
        }
        if (incrementalCommit.isNotEmpty() && !wasAssociate) {
            sessionCommittedText += incrementalCommit
        }
        candidate = incrementalCommit

        if (newCandidates.isNotEmpty()) {
            updateDecodingCandidate()
        } else {
            updateCandidatesValue(emptyList(), emptyList())
        }
        justCommittedAssociateWord = wasAssociate
        return candidate
    }

    /**
     * 对输入的拼音进行查询。
     */
    fun updateDecodingCandidate() {
        // 拼音编码已全部上屏/清空时自动退出笔画筛选，避免残留筛选态遮盖顶栏标点
        if (RimeEngine.showComposition.isBlank() && activeStrokeFilterSequence.isNotEmpty()) {
            activeStrokeFilterSequence.clear()
            activeCandidate = 0
            activeCandidateBar = 0
        }
        // 邮箱联想：域名候选只是追加在正常候选后面，打字照旧走拼音/英文流程
        currentEmailItems = if (isEmailSuggesting) {
            matchedEmailCandidates(RimeEngine.showComposition).also { if (it.isEmpty()) isEmailSuggesting = false }
        } else {
            emptyList()
        }
        val emailItems = currentEmailItems

        // 中英混输：9 键 / 乱序 17 键的英文候选插在第 3 位
        val englishItems = buildEnglishCandidates()
        currentEnglishItems = englishItems

        val candidates = RimeEngine.showCandidates
        val showComposition = RimeEngine.showComposition

        val emailActions = emailActions(emailItems)

        if (showComposition.isNotBlank() && candidates.isEmpty()) {
            isAssociate = false
            val filtered = filterRareCandidates(listOf(CandidateListItem("", showComposition)))
            val (merged, mergedActions) = mergeEnglishCandidates(filtered, englishItems)
            updateCandidatesValue(
                if (emailItems.isEmpty()) merged else merged + emailItems,
                if (emailItems.isEmpty()) mergedActions else mergedActions + emailActions
            )
            return
        }

        if (candidates.isEmpty()) {
            isAssociate = false
            currentEnglishItems = emptyList()
            currentUserEnglishItems = emptyList()
            updateCandidatesValue(emailItems, emailActions)
            return
        }

        isAssociate = showComposition.isBlank()
        var filtered = filterCandidatesByStrokeSequence(candidates, activeStrokeFilterSequence)
        filtered = filterRareCandidates(filtered)
        val (merged, mergedActions) = mergeEnglishCandidates(filtered, englishItems)
        updateCandidatesValue(
            if (emailItems.isEmpty()) merged else merged + emailItems,
            if (emailItems.isEmpty()) mergedActions else mergedActions + emailActions
        )
    }

    /**
     * 根据传入的上下文上屏字词触发动态联想推荐
     */
    fun triggerAssociationWordPrediction(committedText: String) {
        if (committedText.isBlank()) {
            reset()
            return
        }

        // 联想词不是笔画筛选的对象：进入联想前先退出筛选，顶栏标点立即恢复
        clearStrokeFilter()
        val appPrefs = AppPrefs.getInstance()
        val assocMode = appPrefs.input.chinesePredictionMode.getValue()
        if (assocMode == com.yuyan.imemodule.prefs.behavior.ChineseAssociationMode.DISABLED) {
            reset()
            return
        }

        RimeEngine.predictAssociationWords(committedText)
        val assocList = RimeEngine.showCandidates

        if (assocList.isNotEmpty()) {
            isAssociate = true
            activeCandidate = 0
            activeCandidateBar = 0
            val filtered = filterRareCandidates(assocList)
            updateCandidatesValue(filtered)
        } else {
            reset()
        }
    }
}
