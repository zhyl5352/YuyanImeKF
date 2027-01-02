package com.yuyan.inputmethod

import android.view.KeyEvent
import com.yuyan.imemodule.application.CustomConstant
import com.yuyan.imemodule.application.Launcher
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.utils.getEffectiveUnicodeChar
import com.yuyan.inputmethod.core.CandidateListItem
import com.yuyan.inputmethod.core.Rime
import com.yuyan.inputmethod.data.InputKey
import com.yuyan.inputmethod.data.KeyRecordStack
import com.yuyan.inputmethod.util.DoublePinYinUtils
import com.yuyan.inputmethod.util.QwertyPinYinUtils
import com.yuyan.inputmethod.util.T9PinYinUtils
import java.util.Locale

object RimeEngine {
    private val keyRecordStack = KeyRecordStack()
    var showCandidates: List<CandidateListItem> = emptyList() // 所有待展示的候选词
    var showComposition: String = "" // 候选词上方展示的拼音
    /** 引擎原始编码（9 键 / 乱序 17 键是键位字母串，拼音全键是拼音字母），用于中英混输的英文解码 */
    val rawComposition: String
        get() = Rime.compositionText
    var preCommitText: String = "" // 待提交的文字
    /** 导入词库候选在候选栏中的起始下标；-1 表示当前候选没有导入词。导入词统一排在引擎候选之后，避免抢位。 */
    var importedStart: Int = -1
    const val MASK_CASE_LOWER = 0
    /** 算式扫描的初始窗口与最大窗口 */
    const val EXPRESSION_INITIAL_WINDOW = 64
    const val EXPRESSION_MAX_WINDOW = 4096
    /** 导入词库候选最多补几条，避免整屏被第三方词占满 */
    private const val MAX_IMPORTED_CANDIDATES = 4
    private var charCase = 0x0000

    /** 引擎算式扫描结果 */
    sealed interface ExpressionResponse {
        data object None : ExpressionResponse
        data object NeedMore : ExpressionResponse
        class Candidates(val values: List<String>) : ExpressionResponse
    }
    fun init() {
        Rime.getInstance(false)
        syncPrivacyMode()
    }

    fun selectSchema(mod: String): Boolean {
        keyRecordStack.clear()
        charCase = MASK_CASE_LOWER
        Rime.startup(Launcher.instance.context, true)
        syncPrivacyMode()
        return Rime.selectSchema(mod)
    }

    fun getCurrentRimeSchema(): String {
        return Rime.getCurrentRimeSchema()
    }

    /**
     * 当前是不是双拼方案。
     *
     * 双拼的显示串是「一两个键位展开成完整拼音」（ni'hao），字母数本来就和键入的键位串不同，
     * 不能按键入顺序去重排，否则完整拼音会被还原成键位串。
     */
    val isDoublePinYinSchema: Boolean
        get() = runCatching {
            getCurrentRimeSchema().startsWith(CustomConstant.SCHEMA_ZH_DOUBLE_FLYPY)
        }.getOrDefault(false)

    /**
     * 是否输入完毕
     * 注意：必须同时看引擎里的组合串。拼音筛选点选过音节后，引擎把那段音节锁成「已确定的段」，
     * BackSpace 一次能退掉好几个按键记录，会出现「按键栈已空、引擎里还留着 ni 的编码」的状态。
     * 只按按键栈判断的话，后续删除会走到 deleteSurroundingText 分支，永远删不掉那段编码。
     */
    fun isFinish(): Boolean {
        // 14 键流式选词：编码保存在 Pinyin14Decoder.keySeq，引擎 composition 每轮都被清空，
        // 必须按「剩余键码是否为空」判定，否则退格会误判为已结束而去删正文。
        if (is14KeyLayout()) {
            return com.yuyan.inputmethod.util.Pinyin14Decoder.currentKeys().isEmpty()
        }
        return keyRecordStack.isEmpty() && Rime.compositionText.isBlank()
    }

    /** 本次组合真正发给引擎的按键串（T9 是数字、17 键/26 键是键位字母），删除锁死时靠它整串重打 */
    private val rawTyped = StringBuilder()

    /** 14 键布局：引擎挂健康全拼方案 pinyin，A~N 键码由 Kotlin 解码成全拼后重放，绝不再现场部署 */
    private fun is14KeyLayout(): Boolean =
        com.yuyan.imemodule.manager.InputModeSwitcher.skbLayout ==
            com.yuyan.imemodule.manager.InputModeSwitcher.MASK_SKB_LAYOUT_14KEY

    /** 14 键注入候选各自消费的键码数，与 showCandidates 平行；选中后只消费对应前缀，剩余拼音保留 */
    var candidate14KeyConsume: IntArray = IntArray(0)

    /** 一段已重放拼音对应的引擎候选与用户词典标记；缓存命中即可省掉整轮 JNI 重放 */
    private data class Replay14Entry(
        val candidates: List<CandidateListItem>,
        val userFlags: BooleanArray,
    )

    /** 按拼音串缓存 14 键窗口/完整路径的重放结果。LRU 淘汰，容量覆盖常规一句话的输入窗口。 */
    private val replay14Cache = object : LinkedHashMap<String, Replay14Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Replay14Entry>?): Boolean = size > 96
    }

    /** 用户词库、方案或隐私档位变化后，缓存的 isUserDictCandidate 标记不再可靠，必须清空 */
    private fun invalidate14KeyCache() {
        if (replay14Cache.isNotEmpty()) replay14Cache.clear()
    }

    /**
     * 把一段拼音真正重放给引擎，返回候选；userFlags 按原规则按需采集：
     * 完整路径只查 ≥4 字长词，窗口只查前 8 条，避免无谓 JNI。
     */
    private fun replay14Pinyin(pinyin: String, longWordMode: Boolean): Replay14Entry {
        Rime.clearComposition()
        rawTyped.setLength(0)
        for (ch in pinyin) {
            Rime.processKey(ch.code, 0)
            rawTyped.append(ch)
        }
        val cands = Rime.getRimeContext()?.candidates?.asList() ?: emptyList()
        val limit = if (longWordMode) cands.size else minOf(8, cands.size)
        val flags = BooleanArray(cands.size) { i ->
            val need = if (longWordMode) hanCount(cands[i].text) >= 4 else i < limit
            need && runCatching { Rime.isUserDictCandidate(i) }.getOrDefault(false)
        }
        return Replay14Entry(if (longWordMode) cands else cands.take(limit), flags)
    }

    private fun hanCount(text: String): Int =
        text.count { it.code in 0x4E00..0x9FFF || it.code in 0x3400..0x4DBF }

    /**
     * 14 键流式分段选词：候选栏 = 至多 1 条「曾经输入过的长候选词」（用户词典里 ≥4 字的最长词）
     * + 其余全部为 2-3 字短词，避免一次性输入过长时整句硬拼导致候选塌缩成单一长串。
     *
     * 每条候选都绑定「消费键码数」：选中后 [selectCandidate] 只消费它对应的键码前缀，
     * 后面尚未选择的拼音原样留在 Pinyin14Decoder.keySeq 中，继续重放下一批 2-3 字候选，
     * 从而支持连续选词完成整句，不再一选就清空全部拼音。
     *
     * 仍挂健康全拼引擎（pinyin.prism.bin + pinyin.table.bin），绝不现场部署 pinyin_14key，
     * 以免重编共享词库导致切回 9 宫 / 全键盘时音节编号错位。
     */
    fun replay14Key() {
        val decoder = com.yuyan.inputmethod.util.Pinyin14Decoder
        val keys = decoder.currentKeys()
        Rime.clearComposition()
        keyRecordStack.clear()
        rawTyped.setLength(0)
        Rime.getRimeCommit() // 消费可能残留的提交，避免影响本轮合并态
        preCommitText = ""
        candidate14KeyConsume = IntArray(0)
        if (keys.isEmpty()) {
            showComposition = ""
            showCandidates = emptyList()
            importedStart = -1
            return
        }

        val merged = ArrayList<CandidateListItem>()
        val consumes = ArrayList<Int>()
        // 与 merged 平行：该词是否「曾经输入过」（本地词频记忆命中，或引擎用户词典词）
        val userFlags = ArrayList<Boolean>()
        val seen = HashSet<String>()

        fun add(text: String, consume: Int, isUser: Boolean = false): Boolean {
            if (text.isEmpty() || !seen.add(text)) return false
            merged.add(CandidateListItem("", text))
            consumes.add(consume)
            userFlags.add(isUser)
            return true
        }

        // 1) 曾经输入过的词（本地词频记忆）：键码前缀与当前输入串开头精确匹配的词直接进候选，
        //    频次高的排前面；任意长度（含 ≥4 字长词）都命中，选中后按其前缀长度消费键码，
        //    剩余拼音照常保留。
        for ((word, plen, _) in com.yuyan.inputmethod.util.Word14FreqStore.lookup(keys).take(4)) {
            add(word, plen.coerceAtMost(keys.length), true)
        }

        // 2) 输入串足够长时，至多保留 1 条「Rime 用户词典里的长候选词」（从其他布局学来的词）：
        //    重放整串前 8 条完整发音，取 isUserDictCandidate 且 ≥4 字最长的一条。
        //    选中它按字数折算消费键码，长词之后的拼音依旧保留；短串跳过，省去常规打字的整串重放开销。
        if (keys.length >= 8) {
            val fullPaths = decoder.decodeComplete(keys).take(8)
            var longHit: Triple<String, Int, List<String>>? = null // (text, hanCount, syllables)
            for (spaced in fullPaths) {
                // 同一串完整发音在连续按键/退格时常被重复查询，命中缓存即省掉整轮 JNI 重放
                val pinyin = spaced.replace(" ", "")
                val cacheKey = "f:$pinyin"
                val entry = replay14Cache[cacheKey] ?: replay14Pinyin(pinyin, true).also {
                    replay14Cache[cacheKey] = it
                }
                val cands = entry.candidates
                val syls = spaced.split(' ')
                for (i in cands.indices) {
                    val t = cands[i].text
                    val n = hanCount(t)
                    if (n < 4) continue
                    if (entry.userFlags.getOrNull(i) != true) continue
                    if (longHit == null || n > longHit.second) longHit = Triple(t, n, syls)
                }
            }
            longHit?.let { hit ->
                val consume = decoder.fold(hit.third.take(hit.second).joinToString(""))
                    .length.coerceAtMost(keys.length)
                if (consume > 0) add(hit.first, consume, true)
            }
        }

        // 3) 其余为 2-3 字短词：枚举开头 1~3 音节的窗口，重放引擎取候选。
        //    2/3 音节窗口为主体（2-3 字），1 音节窗口（单字）少量垫后补齐。
        val windows = decoder.prefixWindows(3)
        val groups = windows.mapIndexedNotNull { index, w ->
            val cacheKey = "p:${w.pinyin}"
            val cached = replay14Cache[cacheKey]
            val entry = cached ?: replay14Pinyin(w.pinyin, false).also {
                replay14Cache[cacheKey] = it
            }
            if (cached != null && index == windows.lastIndex) {
                // 全部窗口都命中缓存时，引擎 composition 与 rawTyped 还停在上一次的状态；
                // 只补放最后一个窗口，保证引擎侧状态与当前输入串一致。
                replay14Pinyin(w.pinyin, false)
            }
            val cands = entry.candidates
            if (cands.isEmpty()) null else {
                // isUserDictCandidate 与窗口绑定，所以在重放当下采集并随结果一起缓存，
                // 拖到合并阶段再查会查到别的窗口的上下文
                Triple(w, cands, entry.userFlags)
            }
        }
        val multi = groups.filter { it.first.syllables.size >= 2 } // 2-3 音节，主体
        val single = groups.filter { it.first.syllables.size == 1 } // 单字补充

        fun merge(list: List<Triple<com.yuyan.inputmethod.util.Pinyin14Decoder.Window, List<CandidateListItem>, BooleanArray>>, limit: Int) {
            for (round in 0 until 8) {
                for ((w, cands, flags) in list) {
                    val item = cands.getOrNull(round) ?: continue
                    val n = hanCount(item.text)
                    if (n == 0) continue
                    val consume = decoder.consumeKeysForWord(w, n)
                    if (consume <= 0) continue
                    add(item.text, consume, flags.getOrNull(round) ?: false)
                    if (merged.size >= limit) return
                }
            }
        }
        merge(multi, 60)
        merge(single, 72)

        // 词频优先重排：输入过的词（本地词频记忆或引擎用户词典）整体排到从未输入过的词前面，
        // 输入过的词之间按被选频次降序；同组内保持原有轮次交错顺序（按原下标稳定排序）。
        val sortedIdx = merged.indices
            .map { i -> Triple(i, userFlags[i], com.yuyan.inputmethod.util.Word14FreqStore.freq(merged[i].text)) }
            .sortedWith(
                compareByDescending<Triple<Int, Boolean, Int>> { it.second || it.third > 0 }
                    .thenByDescending { it.third }
                    .thenBy { it.first }
            )
        showCandidates = sortedIdx.map { merged[it.first] }
        candidate14KeyConsume = sortedIdx.map { consumes[it.first] }.toIntArray()
        // 注入候选不对应引擎单条 composition 下标，标记为注入候选，选中时直接按文本上屏
        importedStart = if (merged.isNotEmpty()) 0 else -1
        showComposition = decoder.displayComposition(keys)
    }

    fun onNormalKey(event: KeyEvent) {
        val keyCode = event.keyCode
        // 14 键布局：只收 A~N 键码（KeyEvent.KEYCODE_A..N），累积后解码重放全拼；
        // 其余键（隔音符等）不进引擎，避免污染 composition。
        if (is14KeyLayout()) {
            if (keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_N) {
                val key = ('A'.code + keyCode - KeyEvent.KEYCODE_A).toChar()
                com.yuyan.inputmethod.util.Pinyin14Decoder.appendKey(key)
                replay14Key()
            }
            return
        }
        val keyChar = if(keyCode == KeyEvent.KEYCODE_APOSTROPHE) if(isFinish()) '/'.code else '\''.code
            else event.getEffectiveUnicodeChar()
        val mask = if (event.isShiftPressed || (event.metaState and KeyEvent.META_SHIFT_ON != 0)) KeyEvent.META_SHIFT_ON else 0
        if (keyRecordStack.pushKey(event)) {
            Rime.processKey(keyChar, mask)
            if (keyChar > 0) rawTyped.append(keyChar.toChar())
        }
        updateCandidatesOrCommitText()
    }

    fun onDeleteKey() {
        if (is14KeyLayout()) {
            com.yuyan.inputmethod.util.Pinyin14Decoder.backspace()
            replay14Key()
            return
        }
        val before = stripCode(Rime.compositionText)
        if (before.isEmpty()) {
            // 引擎里已经没有组合串了，把残留状态清干净，交给上层去删已上屏的文字
            keyRecordStack.clear()
            rawTyped.setLength(0)
            return
        }
        if (!keyRecordStack.isEmpty()) {
            keyRecordStack.processDelAction()
        } else {
            // 按键栈已经被引擎吃空，但引擎里还留着编码：直接补一次退格
            Rime.processKey(keyRecordStack.getRimeKeycodeByName("BackSpace"), 0)
        }
        var after = stripCode(Rime.compositionText)
        // 拼音筛选：点选过音节后，引擎把那段拼音固定成「已确定的段」，
        // BackSpace 退到它前面就再也退不动了（nihao 里 ni 永远删不掉）。
        // 这里检测「退了等于没退」，用剩下的编码整串重打一遍、少打最后一位。
        if (before == after) {
            val shortened = before.dropLast(1)
            Rime.clearComposition()
            rawTyped.setLength(0)
            if (shortened.isEmpty()) {
                keyRecordStack.clear()
            } else {
                shortened.forEach { ch ->
                    Rime.processKey(ch.code, 0)
                    rawTyped.append(ch)
                }
                keyRecordStack.refillFromCode(shortened)
            }
            after = stripCode(Rime.compositionText)
        } else if (rawTyped.isNotEmpty()) {
            rawTyped.deleteCharAt(rawTyped.length - 1)
        }
        // 让按键栈长度跟引擎里的编码对齐，避免再次出现「引擎还有码、栈已空」
        if (after.isEmpty()) {
            keyRecordStack.clear()
            rawTyped.setLength(0)
        }
        updateCandidatesOrCommitText()
    }

    // 去掉编码里的分隔符/提示符，只留真正的编码字符。
    // 笔画方案的编码是「康熙部首」区字符（⼀⼁⼃⼂⼄，U+2F00..U+2FDF）与「笔画」区字符（U+31C0..U+31EF），
    // 它们既不是字母也不是数字，必须一起保留，否则笔画组合串会被过滤成空串、删除键直接失效。
    private fun stripCode(code: String): String = code.filter {
        it.isLetterOrDigit() || it in '\u2F00'..'\u2FDF' || it in '\u31C0'..'\u31EF'
    }

    fun selectCandidate(index: Int): String? {
        // 导入词库候选排在引擎候选之后，选中时直接上屏，不走引擎
        if (importedStart >= 0 && index >= importedStart && index < showCandidates.size) {
            val selectedText = showCandidates.getOrNull(index)?.text ?: ""
            keyRecordStack.clear()
            rawTyped.setLength(0)
            Rime.clearComposition()
            preCommitText = selectedText
            // 14 键流式选词：只消费该候选对应的键码前缀，剩余拼音原样保留并刷新下一批候选
            if (is14KeyLayout()) {
                val consume = candidate14KeyConsume.getOrNull(index)
                    ?: com.yuyan.inputmethod.util.Pinyin14Decoder.currentKeys().length
                // 词频记忆：记下该词与其消费的键码前缀，下次按同样按键时该词优先展示。
                // 连续选词的组合词组（你 → 说 记下「你说」= MDFHDE）由 Word14FreqStore.record
                // 内部串链完成——整词只靠窗口候选轮次交错很难排进前列，用户选不到就永远记不住；
                // 链放在 Store 里而非引擎，是因为选完一个词编码区常已清空并触发 reset()，引擎侧链会断。
                if (consume > 0 && hanCount(selectedText) > 0) {
                    com.yuyan.inputmethod.util.Word14FreqStore.record(
                        selectedText,
                        com.yuyan.inputmethod.util.Pinyin14Decoder.currentKeys().take(consume)
                    )
                    // 学习会改变用户词典标记，旧缓存的 isUserDictCandidate 结果作废
                    invalidate14KeyCache()
                }
                com.yuyan.inputmethod.util.Pinyin14Decoder.consumePrefix(consume)
                if (com.yuyan.inputmethod.util.Pinyin14Decoder.currentKeys().isEmpty()) {
                    showComposition = ""
                    showCandidates = emptyList()
                    candidate14KeyConsume = IntArray(0)
                    importedStart = -1
                } else {
                    replay14Key()
                    // replay14Key 开头会清 preCommitText，这里恢复本次选中的词作为上屏文本
                    preCommitText = selectedText
                }
            } else {
                com.yuyan.inputmethod.util.Pinyin14Decoder.clearKeys()
                showComposition = ""
                showCandidates = emptyList()
                candidate14KeyConsume = IntArray(0)
                importedStart = -1
            }
            return preCommitText
        }

        Rime.selectCandidate(index)
        keyRecordStack.pushCandidateSelectAction()
        invalidate14KeyCache()
        return updateCandidatesOrCommitText()
    }

    fun getNextPageCandidates(): Array<CandidateListItem> {
        // 14 键的候选是多条发音合并注入的，不能走引擎单条 composition 翻页（会打乱合并态）
        if (is14KeyLayout()) return emptyArray()
        importedStart = -1
        return if (Rime.hasRight()) {
            Rime.processKey(keyRecordStack.getRimeKeycodeByName("Page_Down"), 0)
           val candidates = Rime.getRimeContext()!!.candidates
            when (charCase) {
                KeyEvent.META_SHIFT_ON -> {
                    for (item in candidates) {
                        item.text = item.text.lowercase(Locale.ENGLISH).replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ENGLISH) else it.toString() }
                    }
                }
                KeyEvent.META_CAPS_LOCK_ON -> {
                    for (item in candidates) {
                        item.text = item.text.uppercase(Locale.ENGLISH)
                    }
                }
                else -> {
                    for (item in candidates) {
                        item.text = item.text.lowercase(Locale.ENGLISH)
                    }
                }
            }
            candidates
        } else emptyArray()
    }

    fun selectPinyin(index: Int) {
        if (index !in 0 until pinyinsCount()) return
        // 交给引擎自己按音节选择，不再用 replaceKey 重打一遍
        Rime.selectPinyin(index)
        updateCandidatesOrCommitText()
    }

    fun predictAssociationWords(text: String) {
        val assocMode = AppPrefs.getInstance().input.chinesePredictionMode.getValue()
        if (assocMode == com.yuyan.imemodule.prefs.behavior.ChineseAssociationMode.DISABLED) {
            showCandidates = emptyList()
            showComposition = ""
            return
        }

        // 若输入以空格结束或为空，绝对不强行弹逗号句号或联想词
        if (text.endsWith(" ") || text.endsWith("\t") || text.isBlank()) {
            showCandidates = emptyList()
            showComposition = ""
            return
        }

        val trimmed = text.trim()
        if (trimmed.isNotEmpty()) {
            val lastChar = trimmed.last()
            val isSentenceEnd = lastChar in "。！？.!?"
            if (isSentenceEnd) {
                showCandidates = emptyList()
                showComposition = ""
                return
            }

            val isPunctuation = lastChar in "。！？；：，、,.!?;:\"'()[]《》（）【】"
            val words = Rime.getAssociateList(text).filterNotNull()
            val filteredRimeWords = if (isPunctuation) {
                words.filter { word -> word.none { it in "。！？；：，、,.!?;:\"'()[]《》（）【】" } }
            } else {
                words
            }

            // 联想词全部来自引擎（原版行为），不再自行插入标点/日期建议
            showCandidates = filteredRimeWords.map { CandidateListItem("", it) }.distinctBy { it.text }
            showComposition = ""
        } else {
            showCandidates = emptyList()
            showComposition = ""
        }
    }

    fun selectAssociation(index: Int) {
        val assocMode = AppPrefs.getInstance().input.chinesePredictionMode.getValue()
        Rime.chooseAssociate(index)
        updateCandidatesOrCommitText()
        preCommitText = showCandidates.getOrNull(index)?.text ?: ""

        // 如果是【单次联想】模式：在选中1次联想词上屏后，自动停止第二轮连续联想！
        if (assocMode == com.yuyan.imemodule.prefs.behavior.ChineseAssociationMode.SINGLE_WORD) {
            com.yuyan.imemodule.service.DictDecoder.isAssociate = false
            showCandidates = emptyList()
        }
    }

    /**
     * 原版逻辑：判断候选栏里某个位置的词是否来自 Rime 用户词典（自造词 / 自动学习词）。
     * 排在引擎候选之后的几条是导入词库词，不属于 Rime 用户词典。
     */
    fun isRimeUserDictCandidate(position: Int): Boolean {
        val rimeIndex = rimeCandidateIndex(position) ?: return false
        // 万一某台机器上装的是没带这两个接口的旧 native 库，也只当"不可删"，绝不让输入法崩
        return runCatching { Rime.isUserDictCandidate(rimeIndex) }.getOrDefault(false)
    }

    /**
     * 原版逻辑：精确删除这一条用户词典词。
     * 只删引擎里这一条学习记录，不碰系统词库、不动其它学习词，删完立刻刷新候选。
     */
    fun deleteRimeUserDictCandidate(position: Int): Boolean {
        val rimeIndex = rimeCandidateIndex(position) ?: return false
        val deleted = runCatching { Rime.deleteCandidate(rimeIndex) }.getOrDefault(false)
        invalidate14KeyCache()
        updateCandidatesOrCommitText()
        return deleted
    }

    /** 候选栏位置 → Rime 引擎候选下标；落在导入词库候选区间时返回 null */
    private fun rimeCandidateIndex(position: Int): Int? {
        if (position !in showCandidates.indices) return null
        if (importedStart >= 0 && position >= importedStart) return null
        return position
    }

    fun reset() {
        showCandidates = emptyList()
        importedStart = -1
        showComposition = ""
        preCommitText = ""
        candidate14KeyConsume = IntArray(0)
        keyRecordStack.clear()
        rawTyped.setLength(0)
        com.yuyan.inputmethod.util.Pinyin14Decoder.clearKeys()
        Rime.clearComposition()
        invalidate14KeyCache()
        if(charCase == KeyEvent.META_SHIFT_ON) charCase = MASK_CASE_LOWER
    }

    fun destroy() = Rime.destroy()

    private fun updateCandidatesOrCommitText(): String? {
        val rimeCommit = Rime.getRimeCommit()
        val currentComposition = Rime.compositionText

        if (rimeCommit != null && currentComposition.isBlank()) {
            keyRecordStack.clear()
            rawTyped.setLength(0)
            com.yuyan.inputmethod.util.Pinyin14Decoder.clearKeys()
            preCommitText = rimeCommit.commitText
            preCommitText = if (charCase == KeyEvent.META_SHIFT_ON) {
                preCommitText.lowercase(Locale.ENGLISH).replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ENGLISH) else it.toString() }
            } else if (charCase == KeyEvent.META_CAPS_LOCK_ON) {
                preCommitText.uppercase(Locale.ENGLISH)
            } else {
                preCommitText.lowercase(Locale.ENGLISH)
            }
            showComposition = ""
            showCandidates = emptyList()
            return preCommitText
        } else if (rimeCommit != null) {
            preCommitText = rimeCommit.commitText
            preCommitText = if (charCase == KeyEvent.META_SHIFT_ON) {
                preCommitText.lowercase(Locale.ENGLISH).replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ENGLISH) else it.toString() }
            } else if (charCase == KeyEvent.META_CAPS_LOCK_ON) {
                preCommitText.uppercase(Locale.ENGLISH)
            } else {
                preCommitText.lowercase(Locale.ENGLISH)
            }
        }


        val candidates = Rime.getRimeContext()?.candidates?.asList() ?: emptyList()
        importedStart = -1
        val compositionText = Rime.compositionText
        showCandidates = when {
            compositionText.isNotBlank() -> {
                // 只有"导入词库"这一层还由我们自己注入，自造词/常用语/日期都由引擎直接给候选。
                // 注入位置放在引擎候选之后，并且去掉引擎已有的词、最多补 4 条，
                // 否则整屏都会被第三方词库（比如太极拳词库）占满，正常打字被顶掉。
                val engineTexts = candidates.mapTo(HashSet()) { it.text }
                val imported = CustomEngine.processImportedWords(compositionText)
                    .filterNot { content -> content in engineTexts }
                    .take(MAX_IMPORTED_CANDIDATES)
                if (imported.isEmpty()) {
                    candidates
                } else {
                    importedStart = candidates.size
                    candidates + imported.map { content -> CandidateListItem("词库", content) }
                }
            }
            else -> candidates
        }
        var count = Rime.compositionText.count { it in 'A'..'Z' }
        if (count > 0) {
            keyRecordStack.forEachReversed { inputKey ->
                if (inputKey is InputKey.T9Key) inputKey.consumed = count-- <= 0
            }
        }
        var composition = getCurrentComposition(candidates)
        when (charCase) {
            KeyEvent.META_SHIFT_ON -> {
                for (item in showCandidates) item.text = item.text.lowercase(Locale.ENGLISH).replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ENGLISH) else it.toString() }
                composition = composition.lowercase(Locale.ENGLISH).replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ENGLISH) else it.toString() }
            }
            KeyEvent.META_CAPS_LOCK_ON -> {
                for (item in showCandidates) item.text = item.text.uppercase(Locale.ENGLISH)
                composition = composition.uppercase(Locale.ENGLISH)
            }
            else -> {
                // 候选一页 100 条，逐条 lowercase 每键要新建上百个字符串（大量临时对象、GC 抖动）。
                // 拼音候选本来就没有大写，先整体看一眼，没有大写就整段跳过。
                if (showCandidates.any { c -> c.text.any { it.isUpperCase() } }) {
                    for (item in showCandidates) item.text = item.text.lowercase(Locale.ENGLISH)
                }
                if (composition.any { it.isUpperCase() }) composition = composition.lowercase(Locale.ENGLISH)
            }
        }
        showComposition = composition
        preCommitText = ""
        return null
    }

    /** 上一轮拼音分段的缓存：编码没变就不必再跨 JNI 取一遍（左侧符号/拼音栏每键都会问） */
    private var cachedPrefixKey: String? = null
    private var cachedPrefixs: Array<String> = emptyArray()

    /**
     * 拿到候选词拼音组合（拼音分段由引擎给出）
     */
    fun getPrefixs(): Array<String> {
        val key = Rime.compositionText
        if (key == cachedPrefixKey) return cachedPrefixs
        val value = runCatching { Rime.pinyins() }.getOrDefault(emptyArray())
        cachedPrefixKey = key
        cachedPrefixs = value
        return value
    }

    private fun pinyinsCount(): Int = getPrefixs().size

    val uncommittedComposition: String
        get() {
            if (isFinish()) return ""
            val comp = Rime.composition ?: return ""
            val preedit = comp.preedit ?: return ""
            if (preedit.isEmpty()) return ""
            val selStart = comp.selStart.coerceIn(0, preedit.length)
            val remaining = preedit.substring(selStart)
            val idx = remaining.indexOfFirst { it in 'a'..'z' || it in 'A'..'Z' || it == '\'' || it == ';' || it in '0'..'9' }
            return if (idx >= 0) remaining.substring(idx) else ""
        }

    private fun getCurrentComposition(candidates: List<CandidateListItem>): String {
        val composition = Rime.compositionText
        val rimeSchema = Rime.getCurrentRimeSchema()
        if(rimeSchema == CustomConstant.SCHEMA_EN) return composition
        if(composition.isEmpty()) return ""
        // 9 宫没有候选时也要把键码还原成拼音，否则编码栏只剩一串键码字母
        if(candidates.isEmpty()) return when (rimeSchema) {
            CustomConstant.SCHEMA_ZH_T9 -> com.yuyan.inputmethod.util.T9PinYinUtils.getT9Composition(composition, "")
            CustomConstant.SCHEMA_ZH_14KEY -> com.yuyan.inputmethod.util.Pinyin14Decoder.primaryPinyin(composition)
            else -> composition
        }
        val comment = candidates.firstOrNull()?.comment ?: ""
        val result =  when {
            comment.isNotBlank() && comment.startsWith("~") -> composition
            // 14 键的 composition 是 A~N 键码串，QwertyPinYinUtils 会把它当全拼串拆解出乱串。
            // 这里按全拼规则还原成真实发音（HFD → gai），编码显示由 Pinyin14Decoder 单独负责。
            rimeSchema == CustomConstant.SCHEMA_ZH_14KEY ->
                com.yuyan.inputmethod.util.Pinyin14Decoder.primaryPinyin(composition)
            rimeSchema == CustomConstant.SCHEMA_ZH_T9 -> {
                T9PinYinUtils.getT9Composition(composition, comment)
            }
            rimeSchema.startsWith(CustomConstant.SCHEMA_ZH_DOUBLE_FLYPY) -> {
                if(!AppPrefs.getInstance().keyboardSetting.keyboardDoubleInputKey.getValue()) composition
                else DoublePinYinUtils.getDoublePinYinComposition(rimeSchema, composition, comment)
            }
            else -> {
                QwertyPinYinUtils.getQwertyComposition(composition, comment)
            }
        }
        return if (!composition.endsWith("'") && result.endsWith("'")) result.dropLast(1) else result
    }

    /**
     * 设置输入法搜索参数
     */
    fun setImeOption(option: String, value: Boolean) {
        Rime.setOption(option, value)
    }

    fun setCharCase(charCase: Int) {
        this.charCase = charCase
    }

    /**
     * 扫描 [text] 尾部算式并求值，[window] 为调用方取到的文本窗口大小。
     */
    fun getExpressionCandidates(text: String, window: Int): ExpressionResponse {
        val raw = runCatching { Rime.getExpressionCandidates(text, window) }.getOrDefault("1")
        return when {
            raw.startsWith("1\n") -> ExpressionResponse.Candidates(
                raw.substring(2).lineSequence().filter { it.isNotEmpty() }.toList()
            )
            raw == "2" -> ExpressionResponse.NeedMore
            else -> ExpressionResponse.None
        }
    }

    /** 窗口按 4 倍扩大，超过上限返回 null */
    fun nextExpressionWindow(window: Int): Int? =
        if (window >= EXPRESSION_MAX_WINDOW) null
        else (window * 4).coerceAtMost(EXPRESSION_MAX_WINDOW)

    /**
     * 将当前隐私档位下发给引擎，控制用户词库学习是否开启。
     */
    private fun syncPrivacyMode() {
        val privacy = AppPrefs.getInstance().other.privacyMode.getValue().recordsUserDict
        Rime.setYuyanPrivacyMode(privacy)
        invalidate14KeyCache()
    }

}
