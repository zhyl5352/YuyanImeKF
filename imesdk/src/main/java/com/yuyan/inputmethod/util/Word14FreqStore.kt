package com.yuyan.inputmethod.util

import android.content.Context
import com.yuyan.imemodule.application.Launcher
import org.json.JSONObject

/**
 * 14 键输入词频记忆（本地）。
 *
 * 14 键的候选是 Kotlin 解码后直接注入上屏的，不经过 Rime 的 selectCandidate，
 * 引擎用户词典学不到这些词；这里自己记录「用户从候选栏选中过哪些词、当时对应的
 * 键码前缀是什么」，实现「输入过的词语在候选词中优先展示」：
 *
 * - [record]：每次 14 键选词上屏时记一次（词 + 键码前缀，频次 +1）；
 * - [lookup]：重放候选时，取出键码前缀与当前键码串开头匹配的词
 *   （即用户按同样按键得到过的词，含 ≥4 字长词），按频次降序返回；
 * - [freq]：查询某个词被选中上屏过的次数，用于候选排序加权。
 *
 * 存储：SharedPreferences 单条 JSON；上限 [MAX_ENTRIES] 条，超出淘汰频次最低的词。
 */
object Word14FreqStore {

    private const val PREFS = "yuyan14_word_freq"
    private const val KEY_DATA = "data"
    private const val MAX_ENTRIES = 500

    private class Rec(var keys: String, var count: Int)

    private val map = LinkedHashMap<String, Rec>()

    /** 连续选词链：上一次从候选栏选中的词与其消费的键码前缀，用于组合「词组」记忆。
     *  放在 Store 而非引擎里：14 键流式选词每选完一段编码区常被清空并 reset()，引擎侧链会断；
     *  Store 的内存态跨 reset 存活，「你 → 说」隔段选词也能串成「你说」。 */
    private var lastWord: String = ""
    private var lastKeys: String = ""

    @Volatile private var loaded = false

    @Synchronized
    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        runCatching {
            val raw = Launcher.instance.context
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_DATA, null) ?: return
            val obj = JSONObject(raw)
            val it = obj.keys()
            while (it.hasNext()) {
                val word = it.next()
                val o = obj.optJSONObject(word) ?: continue
                val k = o.optString("k")
                val c = o.optInt("c")
                if (k.isNotEmpty() && c > 0) map[word] = Rec(k, c)
            }
        }
    }

    @Synchronized
    private fun persist() {
        runCatching {
            val obj = JSONObject()
            for ((word, rec) in map) {
                obj.put(word, JSONObject().put("k", rec.keys).put("c", rec.count))
            }
            Launcher.instance.context
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_DATA, obj.toString()).apply()
        }
    }

    /**
     * 记录一次上屏：[word] 选中的词，[keyPrefix] 它消费掉的键码前缀。
     * 同时与上一次选中的词组合成词组记忆（你 → 说 记下「你说」= 两次前缀拼接）：
     * 整词只靠窗口候选轮次交错很难排进前列，用户选不到就永远记不住，必须主动串链。
     * 词组键码前缀上限 [MAX_PHRASE_KEYS]，超过视为长句连打不再组合，避免垃圾词条膨胀。
     */
    @Synchronized
    fun record(word: String, keyPrefix: String) {
        if (word.isEmpty() || keyPrefix.isEmpty()) return
        ensureLoaded()
        put(word, keyPrefix)
        if (lastWord.isNotEmpty() && lastWord != word) {
            val phraseKeys = lastKeys + keyPrefix
            if (phraseKeys.length <= MAX_PHRASE_KEYS) put(lastWord + word, phraseKeys)
        }
        lastWord = word
        lastKeys = keyPrefix
    }

    /** 词组记忆的键码前缀上限 */
    private const val MAX_PHRASE_KEYS = 24

    @Synchronized
    private fun put(word: String, keyPrefix: String) {
        val rec = map[word]
        if (rec == null) {
            if (map.size >= MAX_ENTRIES) {
                map.entries.minByOrNull { it.value.count }?.let { map.remove(it.key) }
            }
            map[word] = Rec(keyPrefix, 1)
        } else {
            rec.count = (rec.count + 1).coerceAtMost(9999)
            rec.keys = keyPrefix
        }
        persist()
    }

    /**
     * 输入串 [keys] 开头能匹配到的「输入过的词」，按频次降序；频次相同时键码前缀更长的
     * （更具体的词/词组）排前面——「你说」和「你」都被记过且频次相近时，优先给出整词。
     * 返回 Triple(词, 键码前缀长, 频次)；键码前缀长即选中该词应消费的键码数。
     */
    @Synchronized
    fun lookup(keys: String): List<Triple<String, Int, Int>> {
        if (keys.isEmpty()) return emptyList()
        ensureLoaded()
        val out = ArrayList<Triple<String, Int, Int>>(8)
        for ((word, rec) in map) {
            if (rec.keys.isNotEmpty() && keys.startsWith(rec.keys)) {
                out.add(Triple(word, rec.keys.length, rec.count))
            }
        }
        out.sortWith(compareByDescending<Triple<String, Int, Int>> { it.third }.thenByDescending { it.second })
        return out
    }

    /** 某个词被选中上屏过的次数；从未选过返回 0 */
    @Synchronized
    fun freq(word: String): Int {
        ensureLoaded()
        return map[word]?.count ?: 0
    }
}
