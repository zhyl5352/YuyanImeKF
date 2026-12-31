package com.yuyan.imemodule.dict

import com.yuyan.imemodule.database.entry.UserWord
import com.yuyan.imemodule.libs.pinyin4j.PinyinHelper
import com.yuyan.imemodule.manager.UserWordManager
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.text.Normalizer

/**
 * Rime 拼音词库（.dict.yaml / .yaml，如雾凇拼音 cn_dicts 目录下的 dict.yaml）解析器。
 * 与 PC 端 YuyanImeK-PC sogou_import.parse_rime_yaml 同算法：
 *  - YAML 头（--- 与 ... 之间）跳过，注释行跳过；
 *  - 词条行格式：词\t拼音(空格分隔音节,可带声调)\t[权重]；
 *  - 去声调符号，ü 拼法统一为 v，lue/nue → lve/nve；
 *  - 同词多读音各自保留一条（打哪个读音都能出词）。
 */
object YamlDictParser {

    private const val BATCH_SIZE = 1000

    private val PY_NORMALIZE = mapOf("lue" to "lve", "nue" to "nve")
    private val VALID_PY = Regex("^[a-z]+$")
    private val MULTI_SPACE = Regex("\\s+")

    fun isYamlDictFile(fileName: String): Boolean {
        val lower = fileName.lowercase()
        return lower.endsWith(".yaml") || lower.endsWith(".yml")
    }

    /** 扩展名不是 yaml 时，嗅探文件头是否像 rime .dict.yaml（Rime dictionary / --- name+sort 头） */
    fun looksLikeYamlContent(file: File): Boolean {
        if (!file.exists() || file.length() < 8) return false
        return runCatching {
            val head = ByteArray(minOf(2048L, file.length()).toInt())
            FileInputStream(file).use { it.read(head) }
            val text = String(head, StandardCharsets.UTF_8)
            if (text.contains("Rime dictionary", ignoreCase = true)) return true
            val hasHeaderStart = text.lineSequence().any { it.trim() == "---" }
            val hasHeaderEnd = text.lineSequence().any { it.trim() == "..." }
            hasHeaderStart && hasHeaderEnd && text.contains("sort:")
        }.getOrDefault(false)
    }

    /** 流式解析文件，分批回调 UserWord（fileName 已填），返回总条数。大词库（55 万条）避免整表驻留内存。 */
    fun parseFile(file: File, fileName: String, onBatch: (List<UserWord>) -> Unit): Int {
        var total = 0
        BufferedReader(InputStreamReader(BufferedInputStream(FileInputStream(file)), StandardCharsets.UTF_8), 1 shl 16).use { reader ->
            val batch = ArrayList<UserWord>(BATCH_SIZE)
            var inHeader = false
            var firstLine = true
            while (true) {
                var line = reader.readLine() ?: break
                if (firstLine) {
                    firstLine = false
                    if (line.startsWith("\uFEFF")) line = line.substring(1)
                }
                val t = line.trim()
                if (t == "---") {
                    inHeader = true
                    continue
                }
                if (t == "...") {
                    inHeader = false
                    continue
                }
                if (inHeader || t.isEmpty() || t.startsWith("#")) continue
                val uw = parseLine(line, fileName) ?: continue
                batch.add(uw)
                total++
                if (batch.size >= BATCH_SIZE) {
                    onBatch(batch)
                    batch.clear()
                }
            }
            if (batch.isNotEmpty()) onBatch(batch)
        }
        return total
    }

    fun parse(inputStream: InputStream, fileName: String): List<UserWord> {
        val result = ArrayList<UserWord>(1024)
        var inHeader = false
        var firstLine = true
        BufferedReader(InputStreamReader(inputStream, StandardCharsets.UTF_8), 1 shl 16).use { reader ->
            while (true) {
                var line = reader.readLine() ?: break
                if (firstLine) {
                    firstLine = false
                    if (line.startsWith("\uFEFF")) line = line.substring(1)
                }
                val t = line.trim()
                if (t == "---") {
                    inHeader = true
                    continue
                }
                if (t == "...") {
                    inHeader = false
                    continue
                }
                if (inHeader || t.isEmpty() || t.startsWith("#")) continue
                val uw = parseLine(line, fileName) ?: continue
                result.add(uw)
            }
        }
        return result
    }

    fun parseBytes(fileName: String, bytes: ByteArray): List<UserWord> =
        parse(ByteArrayInputStream(bytes), fileName)

    private fun parseLine(line: String, fileName: String): UserWord? {
        val s = line.trimEnd('\r', '\n')
        if (s.isEmpty() || s.startsWith("#")) return null
        val parts = s.split('\t')
        if (parts.size < 2) return null
        val word = parts[0].trim()
        if (word.isEmpty() || !ScelParser.isAcceptableWord(word)) return null

        val rawPy = stripTones(parts[1]).trim()
        if (rawPy.isEmpty()) return null
        val syllables = rawPy.split(MULTI_SPACE).filter { it.isNotEmpty() }
        if (syllables.isEmpty()) return null
        val normalized = ArrayList<String>(syllables.size)
        for (py in syllables) {
            if (!VALID_PY.matches(py)) return null
            normalized.add(PY_NORMALIZE[py] ?: py)
        }

        var freq = 0
        if (parts.size >= 3) {
            val w = parts[2].trim()
            if (w.isNotEmpty()) {
                freq = (w.toDoubleOrNull() ?: 0.0).coerceIn(0.0, 100_000_000.0).toInt()
            }
        }

        val pinyin = normalized.joinToString(" ")
        val head = normalized.joinToString("") { it.take(1) }
            .ifBlank { runCatching { PinyinHelper.getPinYinHeadChar(word).lowercase() }.getOrDefault("") }
        val t9 = UserWordManager.wordToT9Key(pinyin)
        return UserWord(
            word = word,
            pinyin = pinyin,
            pinyinHead = head,
            t9 = t9,
            frequency = freq,
            fileName = fileName
        )
    }

    /** 去声调符号（ā→a），ü/ǖǘǚǜ 统一成 v（rime 用 v 表示 ü），避免 NFD 去声调时把 ü 变成 u。 */
    private fun stripTones(raw: String): String {
        val s = raw.replace('ü', 'v')
            .replace('ǖ', 'v').replace('ǘ', 'v').replace('ǚ', 'v').replace('ǜ', 'v')
            .replace('Ü', 'v')
        val nfd = Normalizer.normalize(s, Normalizer.Form.NFD)
        val sb = StringBuilder(nfd.length)
        for (c in nfd) {
            if (Character.getType(c) != Character.NON_SPACING_MARK.toInt()) sb.append(c)
        }
        return sb.toString().lowercase()
    }
}
