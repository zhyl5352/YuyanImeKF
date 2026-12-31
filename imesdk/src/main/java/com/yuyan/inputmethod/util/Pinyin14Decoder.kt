package com.yuyan.inputmethod.util

/**
 * 14 键全拼解码器。
 *
 * 键面分组（与 KeyPreset.key14Preset、pinyin_14key.schema.yaml 的 xlit 一致）：
 *   A=QW B=ER C=TY D=UI E=OP F=AS G=DF H=GH I=JK J=L K=ZX L=CV M=BN N=M
 * 按键送进引擎的是大写 A~N 键码，引擎的 preedit 因此是一串「HFD」这样的键码串，
 * 与键面上的 QW/ER/TY… 毫无对应关系。本对象负责把键码串还原成用户按过的键面字母，
 * 并按全拼规则推断备选发音：
 *
 * - 首字母非元音时按辅音声母处理，声母只是音节前缀、不是独立音节；
 * - 后续字母既可能是声母的第二字母（s+h→sh、z+h→zh、c+h→ch），也可能是韵母；
 * - 只保留能完整切分成合法拼音音节的路径，音节数少者优先；未成音节时给出合法前缀。
 *
 * 例：/GH/+/AS/+/UI/ = HFD → gai、hai；/AS/+/GH/+/UI/ = FHD → shi、shu。
 */
object Pinyin14Decoder {

    /** 键码 → 该键面上的字母（小写） */
    private val KEY_LETTERS = mapOf(
        'A' to "qw", 'B' to "er", 'C' to "ty", 'D' to "ui", 'E' to "op", 'F' to "as",
        'G' to "df", 'H' to "gh", 'I' to "jk", 'J' to "l", 'K' to "zx", 'L' to "cv",
        'M' to "bn", 'N' to "m"
    )

    /** 键码 → 键面显示标签（与 KeyPreset.key14Preset 第一项逐项一致） */
    val KEY_LABELS = mapOf(
        'A' to "QW", 'B' to "ER", 'C' to "TY", 'D' to "UI", 'E' to "OP", 'F' to "AS",
        'G' to "DF", 'H' to "GH", 'I' to "JK", 'J' to "L", 'K' to "ZX", 'L' to "CV",
        'M' to "BN", 'N' to "M"
    )

    /**
     * 合法拼音音节全集（418 个，v 表示 ü）。
     * 取自项目既有的 T9PinYinUtils.pinyinMap / LX17PinYinUtils.lx17PinyinMap，
     * 补齐标准零声母与声韵组合，并剔除只能作声母前缀的单字母/纯声母项。
     */
    private const val SYLLABLE_DATA =
        "a ai an ang ao " +
        "ba bai ban bang bao bei ben beng bi bian biang biao bie bin bing bo bu " +
        "ca cai can cang cao ce cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo " +
        "da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du duan duang dui dun duo " +
        "e ei en eng er " +
        "fa fan fang fei fen feng fiao fo fou fu fuo " +
        "ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo " +
        "ha hai han hang hao he hei hen heng hiu hong hou hu hua huai huan huang hui hun huo " +
        "ja ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun " +
        "ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo " +
        "la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lun luo lv lve " +
        "ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu muo " +
        "na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nuo nv nve " +
        "o ou " +
        "pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu " +
        "qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun " +
        "ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo " +
        "sa sai san sang sao se sen seng sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo " +
        "ta tai tan tang tao te tei teng ti tian tiao tie ting tong tou tu tuan tui tun tuo " +
        "wa wai wan wang wei wen weng wo wu " +
        "xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun " +
        "ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun " +
        "za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo"

    private val SYLLABLES: Set<String> by lazy {
        SYLLABLE_DATA.split(' ').filter { it.isNotEmpty() }.toHashSet()
    }

    /** 所有音节的非空前缀，即「合法的中间状态」（含 sh / zh / ch 这类组合声母） */
    private val PREFIXES: Set<String> by lazy {
        val set = HashSet<String>(512)
        for (s in SYLLABLES) {
            for (i in 1..s.length) set.add(s.substring(0, i))
        }
        set
    }

    private val LETTER_TO_KEY: Map<Char, Char> by lazy {
        val map = HashMap<Char, Char>(26)
        for ((key, letters) in KEY_LETTERS) for (c in letters) map[c] = key
        map
    }

    private const val MAX_RESULTS = 24

    private var cachedSequence: String = ""
    private var cachedResults: List<String> = emptyList()
    private var selected = -1

    /** 当前键入的 A~N 键码序列（14 键布局下由 RimeEngine 维护，解码后重放全拼给引擎） */
    private var keySeq: String = ""

    /** 当前键码串（供显示层构造键面分组 + 推断发音） */
    @Synchronized
    fun currentKeys(): String = keySeq

    /** 当前备选发音列表中被点选的一项，未选为 -1；编码串一变即失效 */
    val selectedIndex: Int
        @Synchronized get() = if (selected in cachedResults.indices) selected else -1

    /** 追加一个 A~N 键码，返回最新键码串 */
    @Synchronized
    fun appendKey(key: Char): String {
        if (key.uppercaseChar() in KEY_LETTERS) keySeq += key.uppercaseChar()
        return keySeq
    }

    /** 退掉最后一个键码，返回最新键码串 */
    @Synchronized
    fun backspace(): String {
        if (keySeq.isNotEmpty()) keySeq = keySeq.dropLast(1)
        return keySeq
    }

    /**
     * 消费开头 [count] 个键码（流式选词：选中一个短词后只吃掉它对应的拼音，
     * 后面尚未选择的拼音原样保留，可继续出 2-3 字候选连续选完）。
     */
    @Synchronized
    fun consumePrefix(count: Int): String {
        if (count > 0) keySeq = if (count >= keySeq.length) "" else keySeq.substring(count)
        selected = -1
        cachedSequence = ""
        cachedResults = emptyList()
        return keySeq
    }

    /** 当前 1~3 音节窗口的一条发音路径 */
    data class Window(
        val pinyin: String,          // 去空格的拼音串，供重放引擎
        val syllables: List<String>, // 音节列表，供按候选字数折算消费键码
        val consumeKeys: Int,        // 该窗口对应的键码前缀长度
    )

    /**
     * 枚举当前键码串开头 1~[maxSyllables] 个音节的所有合法完整发音窗口。
     *
     * 14 键每个键贡献 1 个字母，故 s 个音节至多占 s*3 个键码。枚举前缀长度
     * L = 1..min(keySeq.length, maxSyllables*3)，对每个前缀求「能完整切分成合法
     * 音节」的发音（不取进行中的前缀），得到 {(发音, 消费键码 L)}。
     * 由于 decode 的每条完整路径 fold 后必然精确等于其前缀键码，消费键码数恒为 L，
     * 与具体发音无关；再用候选词字数 k 取前 k 个音节的 fold 长度即可精确扣键。
     */
    @Synchronized
    fun prefixWindows(maxSyllables: Int = 3): List<Window> {
        val out = LinkedHashMap<String, Window>()
        val maxKeys = minOf(keySeq.length, maxSyllables * 3)
        for (l in 1..maxKeys) {
            val prefix = keySeq.take(l)
            for (spaced in decodeComplete(prefix)) {
                val syls = spaced.split(' ')
                if (syls.size in 1..maxSyllables) {
                    val pin = spaced.replace(" ", "")
                    if (!out.containsKey(pin)) out[pin] = Window(pin, syls, l)
                }
            }
        }
        return out.values.toList()
    }

    /** 按候选词字数 k 折算应消费的键码数：取窗口发音前 k 个音节的 fold 长度 */
    fun consumeKeysForWord(window: Window, wordChars: Int): Int {
        if (wordChars <= 0) return 0
        val k = minOf(wordChars, window.syllables.size)
        return fold(window.syllables.take(k).joinToString("")).length
            .coerceAtMost(window.consumeKeys)
    }

    /** 只返回能完整切分为合法音节的发音（不返回进行中的前缀），按「音节数少 → 字典序」排 */
    @Synchronized
    fun decodeComplete(sequence: String): List<String> {
        val keys = normalize(sequence)
        if (keys.isEmpty()) return emptyList()
        val complete = LinkedHashSet<String>(MAX_RESULTS)
        val visited = HashSet<Triple<Int, String, List<String>>>()
        fun dfs(index: Int, current: String, parts: List<String>) {
            if (complete.size >= MAX_RESULTS) return
            if (index == keys.length) {
                if (current in SYLLABLES) complete.add((parts + current).joinToString(" "))
                return
            }
            if (!visited.add(Triple(index, current, parts))) return
            val letters = KEY_LETTERS[keys[index]].orEmpty()
            for (c in letters) {
                val next = current + c
                if (next in PREFIXES) dfs(index + 1, next, parts)
                if (current in SYLLABLES && "$c" in PREFIXES) {
                    dfs(index + 1, "$c", parts + current)
                }
            }
        }
        dfs(0, "", emptyList())
        return complete.sortedWith(compareBy<String> { it.count { c -> c == ' ' } + 1 }.thenBy { it })
    }

    /** 清空键码序列与选中态 */
    @Synchronized
    fun clearKeys() {
        keySeq = ""
        cachedSequence = ""
        cachedResults = emptyList()
        selected = -1
    }

    /** 当前键码串对应的备选发音 */
    @Synchronized
    fun currentResults(): List<String> = decode(keySeq)

    /** 当前应重放给全拼引擎的发音：点选项优先，否则主发音；无完整音节时返回空串 */
    @Synchronized
    fun enginePinyin(): String {
        val res = decode(keySeq)
        if (res.isEmpty()) return ""
        val pick = if (selected in res.indices) res[selected] else res[0]
        return pick.replace(" ", "")
    }

    /**
     * 供候选合并重放的多条发音（去空格的完整拼音串），最多 [limit] 条。
     * 点选项置顶、其余按「音节数少 → 字典序」排；这样「不是」(MDFHD) 的
     * bu shi / bi shi / ni shi 等发音都会参与重放，各自高频词都能进候选栏。
     */
    @Synchronized
    fun replayPinyins(limit: Int = 12): List<String> {
        val res = decode(keySeq)
        if (res.isEmpty()) return emptyList()
        val ordered = if (selected in res.indices) {
            listOf(res[selected]) + res.filterIndexed { i, _ -> i != selected }
        } else res
        return ordered.take(limit).map { it.replace(" ", "") }
    }

    /** 只保留 A~N 的键码，忽略分词符与其它字符 */
    private fun normalize(sequence: String): String =
        sequence.uppercase().filter { it in KEY_LETTERS }

    /** 键码串 → 用户按过的键面字母组，如 HFD → "GH AS UI" */
    fun keyGroups(sequence: String): String =
        normalize(sequence).map { KEY_LABELS[it].orEmpty() }.joinToString(" ")

    /** 拼音串 → 键码串，与 schema 的 xlit 一致，可用于校验引擎给回的 comment */
    fun fold(syllable: String): String =
        syllable.lowercase().map { LETTER_TO_KEY[it]?.toString().orEmpty() }.joinToString("")

    /**
     * 键码串 → 备选发音（可点选的拼音分段），按「音节数少 → 字典序」排。
     * 若还没有任何一条能完整切成音节的路线，则退回当前合法的音节前缀，
     * 例如 /AS/+/GH/ = FH 只有 sh、a g、s h 这类进行中的状态。
     */
    @Synchronized
    fun decode(sequence: String): List<String> {
        val keys = normalize(sequence)
        if (keys.isEmpty()) {
            cachedSequence = ""
            cachedResults = emptyList()
            selected = -1
            return emptyList()
        }
        if (keys == cachedSequence) return cachedResults

        val complete = LinkedHashSet<String>(MAX_RESULTS)
        val partial = LinkedHashSet<String>(MAX_RESULTS)
        val visited = HashSet<Triple<Int, String, List<String>>>()

        fun dfs(index: Int, current: String, parts: List<String>) {
            if (complete.size >= MAX_RESULTS && partial.size >= MAX_RESULTS) return
            if (index == keys.length) {
                if (current in SYLLABLES && complete.size < MAX_RESULTS) {
                    complete.add((parts + current).joinToString(" "))
                } else if (current in PREFIXES && partial.size < MAX_RESULTS) {
                    partial.add((parts + current).joinToString(" "))
                }
                return
            }
            if (!visited.add(Triple(index, current, parts))) return
            val letters = KEY_LETTERS[keys[index]].orEmpty()
            for (c in letters) {
                // 1) 继续拼当前音节：首字母是声母、后续字母补成 sh/zh/ch 或接韵母
                val next = current + c
                if (next in PREFIXES) dfs(index + 1, next, parts)
                // 2) 当前音节已完整，用这个字母另起一个音节
                if (current in SYLLABLES && "$c" in PREFIXES) {
                    dfs(index + 1, "$c", parts + current)
                }
            }
        }
        dfs(0, "", emptyList())

        val comparator = compareBy<String> { it.count { c -> c == ' ' } + 1 }.thenBy { it }
        val results = if (complete.isNotEmpty()) {
            complete.sortedWith(comparator)
        } else {
            partial.sortedWith(comparator)
        }
        cachedSequence = keys
        cachedResults = results
        selected = -1
        return results
    }

    /**
     * 候选栏上方那行编码：只显示可能的音节组合（如 "gai / hai …"），
     * 不再显示按键分组字母串（GH AS UI），键序与拼音无对应关系、只会干扰阅读。
     */
    @Synchronized
    fun displayComposition(sequence: String): String {
        val keys = normalize(sequence)
        if (keys.isEmpty()) return ""
        // 流式分段选词下，只显示当前待选 2-3 字的音节组合，避免整句长发音淹没视野
        val wins = prefixWindows(3).let { all ->
            val multi = all.filter { it.syllables.size >= 2 }
            if (multi.isNotEmpty()) multi else all
        }
        if (wins.isEmpty()) {
            // 还没有任何完整音节：显示进行中的音节前缀（如 f、s h），同样不出现键面字母
            val partial = decode(keys).firstOrNull() ?: return ""
            return "$partial …"
        }
        val chosen = wins.take(3).map { it.syllables.joinToString(" ") }
        val more = if (wins.size > chosen.size) " …" else ""
        return "${chosen.joinToString(" / ")}$more"
    }

    /** 引擎 showComposition 用的主发音（无完整音节时退回原始键码串） */
    fun primaryPinyin(sequence: String): String {
        val keys = normalize(sequence)
        if (keys.isEmpty()) return ""
        return decode(keys).firstOrNull()?.replace(" ", "")?.ifEmpty { keys } ?: keys
    }

    /** 点选某条备选发音，仅影响显示与高亮，不改引擎 composition */
    @Synchronized
    fun select(index: Int) {
        if (index in cachedResults.indices) selected = index
    }

    @Synchronized
    fun clearSelection() {
        selected = -1
    }
}
