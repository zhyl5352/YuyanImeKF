package com.yuyan.imemodule.dict

import io.airlift.compress.zstd.ZstdInputStream
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Fcitx5 / libime 拼音词库 .dict 原生解析（与 PC 端 YuyanImeK-PC fcitx_dict.py 同算法）。
 *
 * 文件 = magic(be32) + version(be32) + [version==2 ? ZSTD 流 : 原始] DATrie
 * magic  = 0x000FC613
 * DATrie = uint32 tail_len + uint32 size
 *          + tail[tail_len]                               # 后缀 + 值（4 字节 LE float，紧跟 '\0' 后）
 *          + nodes[size] { int32 base, int32 check }      # 大端；base<0 指向 tail；
 *                                                         # 标签 0 子节点 = 终止值（float 位模式）
 *          + 其余遍历用不到
 * key    = 每音节 2 字节（声母码 + 韵母码）+ '!' + UTF-8 汉字
 */
object FcitxDictParser {

    private const val MAGIC = 0x000FC613
    private const val VER_RAW = 1
    private const val VER_ZSTD = 2
    private const val MAX_DECOMPRESSED = 256 * 1024 * 1024

    private val INITIALS = arrayOfNulls<String>(128).apply {
        // PinyinInitial 枚举字符 → 拼音声母（pinyinencoder.cpp initialMapArray）
        this[0x41] = "b"; this[0x42] = "p"; this[0x43] = "m"; this[0x44] = "f"
        this[0x45] = "d"; this[0x46] = "t"; this[0x47] = "n"; this[0x48] = "l"
        this[0x49] = "g"; this[0x4A] = "k"; this[0x4B] = "h"; this[0x4C] = "j"
        this[0x4D] = "q"; this[0x4E] = "x"; this[0x4F] = "zh"; this[0x50] = "ch"
        this[0x51] = "sh"; this[0x52] = "r"; this[0x53] = "z"; this[0x54] = "c"
        this[0x55] = "s"; this[0x56] = "y"; this[0x57] = "w"; this[0x58] = ""
    }

    private val FINALS = arrayOfNulls<String>(128).apply {
        this[0x41] = "a"; this[0x42] = "ai"; this[0x43] = "an"; this[0x44] = "ang"
        this[0x45] = "ao"; this[0x46] = "e"; this[0x47] = "ei"; this[0x48] = "en"
        this[0x49] = "eng"; this[0x4A] = "er"; this[0x4B] = "o"; this[0x4C] = "ong"
        this[0x4D] = "ou"; this[0x4E] = "i"; this[0x4F] = "ia"; this[0x50] = "ie"
        this[0x51] = "iao"; this[0x52] = "iu"; this[0x53] = "ian"; this[0x54] = "in"
        this[0x55] = "iang"; this[0x56] = "ing"; this[0x57] = "iong"; this[0x58] = "u"
        this[0x59] = "ua"; this[0x5A] = "uo"; this[0x5B] = "uai"; this[0x5C] = "ui"
        this[0x5D] = "uan"; this[0x5E] = "un"; this[0x5F] = "uang"; this[0x60] = "v"
        this[0x61] = "ve"; this[0x62] = "ue"; this[0x63] = "ng"; this[0x64] = ""
        for (i in 0 until 26) this[0x65 + i] = (('A'.code + i)).toChar().toString()
    }

    fun isFcitxDict(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val magic = ByteBuffer.wrap(bytes, 0, 4).order(ByteOrder.BIG_ENDIAN).int
        val ver = ByteBuffer.wrap(bytes, 4, 4).order(ByteOrder.BIG_ENDIAN).int
        return magic == MAGIC && (ver == VER_RAW || ver == VER_ZSTD)
    }

    fun isFcitxDictFile(file: File): Boolean {
        if (!file.exists() || file.length() < 12) return false
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val magic = raf.readInt()
                val ver = raf.readInt()
                magic == MAGIC && (ver == VER_RAW || ver == VER_ZSTD)
            }
        }.getOrDefault(false)
    }

    /** 解析文件，按批回调 (词, 空格分隔拼音, 词频)，返回总有效条数。v2 需传入临时文件用于解压落盘。 */
    fun parseFile(file: File, tempFile: File, onBatch: (List<Triple<String, String, Int>>) -> Unit): Int {
        val raf = RandomAccessFile(file, "r")
        val magic: Int
        val ver: Int
        try {
            magic = raf.readInt()
            ver = raf.readInt()
        } finally {
            raf.close()
        }
        if (magic != MAGIC) throw IllegalArgumentException("不是 fcitx5/libime .dict 格式")
        if (ver != VER_RAW && ver != VER_ZSTD) throw IllegalArgumentException("不支持的 .dict 版本：$ver")

        val raw: ByteArray = when (ver) {
            VER_RAW -> {
                val len = (file.length() - 8).toInt()
                if (len <= 0) return 0
                ByteArray(len).also { out ->
                    RandomAccessFile(file, "r").use { r ->
                        r.seek(8)
                        r.readFully(out)
                    }
                }
            }
            else -> {
                try {
                    FileInputStream(file).use { fis ->
                        val skip = 8
                        var skipped = 0L
                        while (skipped < skip) {
                            val n = fis.skip(skip - skipped)
                            if (n <= 0) break
                            skipped += n
                        }
                        ZstdInputStream(BufferedInputStream(fis, 65536)).use { zis ->
                            FileOutputStream(tempFile).use { fos ->
                                val buf = ByteArray(65536)
                                var total = 0
                                while (true) {
                                    val r = zis.read(buf)
                                    if (r < 0) break
                                    total += r
                                    if (total > MAX_DECOMPRESSED) throw IllegalStateException("词库解压后过大")
                                    fos.write(buf, 0, r)
                                }
                            }
                        }
                    }
                    tempFile.readBytes()
                } finally {
                    runCatching { tempFile.delete() }
                }
            }
        }
        return parseRaw(raw, onBatch)
    }

    /** 内存字节版解析（适合小词库 / 已读入内存的场景） */
    fun parseBytes(fileName: String, bytes: ByteArray): List<Triple<String, String, Int>> {
        val result = ArrayList<Triple<String, String, Int>>()
        val magic = ByteBuffer.wrap(bytes, 0, 4).order(ByteOrder.BIG_ENDIAN).int
        val ver = ByteBuffer.wrap(bytes, 4, 4).order(ByteOrder.BIG_ENDIAN).int
        if (magic != MAGIC) return result
        val raw: ByteArray = when (ver) {
            VER_RAW -> bytes.copyOfRange(8, bytes.size)
            VER_ZSTD -> {
                val bos = ByteArrayOutputStream(4 * 1024 * 1024)
                ZstdInputStream(ByteArrayInputStream(bytes, 8, bytes.size - 8)).use { zis ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val r = zis.read(buf)
                        if (r < 0) break
                        if (bos.size() + r > MAX_DECOMPRESSED) throw IllegalStateException("词库解压后过大")
                        bos.write(buf, 0, r)
                    }
                }
                bos.toByteArray()
            }
            else -> return result
        }
        parseRaw(raw) { batch ->
            for (t in batch) {
                if (ScelParser.isAcceptableWord(t.first)) result.add(t)
            }
        }
        return result
    }

    private fun parseRaw(raw: ByteArray, onBatch: (List<Triple<String, String, Int>>) -> Unit): Int {
        if (raw.size < 8) return 0
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
        val tailLen = bb.getInt(0)
        val size = bb.getInt(4)
        if (tailLen <= 0 || size <= 0 || tailLen > raw.size - 8 || size > (raw.size - 8 - tailLen) / 8) return 0

        val tailOffset = 8
        val nodesOffset = 8 + tailLen
        val keyBuf = ByteArray(256)
        var emitted = 0
        val batch = ArrayList<Triple<String, String, Int>>(2048)

        fun flush() {
            if (batch.isNotEmpty()) {
                onBatch(batch.toList())
                batch.clear()
            }
        }

        fun acceptKey(len: Int, valBits: Int) {
            if (len <= 2) return
            val f = Float.fromBits(valBits)
            val key = keyBuf
            var sep = -1
            for (i in 0 until len) {
                if (key[i].toInt() == 0x21) {
                    sep = i
                    break
                }
            }
            if (sep <= 0 || (sep and 1) != 0) return
            val sb = StringBuilder(sep)
            var i = 0
            while (i < sep) {
                val iniCode = key[i].toInt() and 0xFF
                val finCode = key[i + 1].toInt() and 0xFF
                if (iniCode >= 128 || finCode >= 128) return
                val ini = INITIALS[iniCode] ?: return
                val fin = FINALS[finCode] ?: return
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(ini).append(fin)
                i += 2
            }
            val word = try {
                String(key, sep + 1, len - sep - 1, Charsets.UTF_8)
            } catch (_: Throwable) {
                return
            }
            if (word.isEmpty()) return
            val freq = if (!f.isNaN() && f > 0f && f < Int.MAX_VALUE) f.roundToInt() else 0
            batch.add(Triple(word, sb.toString(), freq))
            emitted++
            if (batch.size >= 2048) flush()
        }

        fun readFloatLE(offset: Int): Int {
            return (raw[offset].toInt() and 0xFF) or
                ((raw[offset + 1].toInt() and 0xFF) shl 8) or
                ((raw[offset + 2].toInt() and 0xFF) shl 16) or
                ((raw[offset + 3].toInt() and 0xFF) shl 24)
        }

        fun dfs(idx: Int, len: Int) {
            val p = nodesOffset + idx * 8
            val base = bb.getInt(p)
            if (base < 0) {
                val off = -base
                if (off >= tailLen) return
                val absOff = tailOffset + off
                var e = absOff
                val tailEnd = tailOffset + tailLen
                while (e < tailEnd && raw[e].toInt() != 0) e++
                if (e + 5 > tailEnd) return
                val suffixLen = e - absOff
                if (len + suffixLen > keyBuf.size) return
                System.arraycopy(raw, absOff, keyBuf, len, suffixLen)
                val total = len + suffixLen
                if (total > 2) {
                    val bits = readFloatLE(e + 1)
                    acceptKey(total, bits)
                }
                return
            }
            if (base >= size) return
            val termP = nodesOffset + base * 8
            if (bb.getInt(termP + 4) == idx) {
                val bits = base
                if (bits != 0x7FC00001 && bits != 0x7FC00002 && len > 2) {
                    acceptKey(len, bits)
                }
            }
            for (c in 1..255) {
                val to = base xor c
                if (to in 0 until size) {
                    if (bb.getInt(nodesOffset + to * 8 + 4) == idx) {
                        if (len < keyBuf.size) {
                            keyBuf[len] = c.toByte()
                            dfs(to, len + 1)
                        }
                    }
                }
            }
        }

        dfs(0, 0)
        flush()
        return emitted
    }
}
