package com.yuyan.imemodule.speech

import android.content.Context
import android.util.Log
import androidx.preference.PreferenceManager
import com.yuyan.imemodule.prefs.behavior.RecognitionMode
import com.yuyan.imemodule.service.AsrInferenceClient
import org.json.JSONArray
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream

/**
 * 独立第三套离线语音后端，封装 TinyASR Rust 静态库。
 * 与 [OfflineAsrBackend]（X-ASR + SenseVoice）互不引用，模型目录、native 句柄均独立。
 *
 * 回调契约与 [AsrBackend] 一致：partial 走实时上屏，stop 后回传最终文本。
 *
 * 识别模式：
 * - [RecognitionMode.STREAMING_ONLY]：纯 TinyASR 直通，结果直接上屏。
 * - [RecognitionMode.TWO_PASS]：TinyASR 边说边录出初稿，结束后把整段录音交
 *   SenseVoice 定稿模型重听做第二遍校验；定稿缺失/失败/为空时回退初稿。
 */
class TinyAsrBackend(private val context: Context) : AsrBackend {

    private companion object {
        const val TAG = "TinyAsrBackend"
        const val LANG = "zh"
        private const val PREF_RECOGNITION_MODE = "voice_recognition_mode"
    }

    override val name: String = "TinyASR"

    private val modelManager = TinyAsrModelManager(context)

    @Volatile
    private var modelsHandle = 0L
    @Volatile
    private var sessionHandle = 0L
    @Volatile
    private var initialized = false

    private var resultCallback: ((String) -> Unit)? = null
    private var partialResultCallback: ((String) -> Unit)? = null
    private var stateCallback: ((RecognitionState) -> Unit)? = null
    private var errorCallback: ((String) -> Unit)? = null
    private var segmentCommitCallback: ((String) -> Unit)? = null

    // 上下文偏置：主线程在 start 前写入，录音线程在 start 中读取，故用 @Volatile。
    @Volatile private var contextTitle: String? = null
    @Volatile private var contextDescription: String? = null
    @Volatile private var contextCaption: String? = null
    @Volatile private var contextScore = 0f

    // 本次会话中已通过 commit 事件逐段定稿并上屏的文字（按引擎顺序拼接）。
    // 只在录音线程读写：processAudioChunk 与 stop 同属该线程。
    private var committedText = ""

    // 第二遍定稿（结合档）：模式、onnx service 客户端、refiner 是否就绪、整段 PCM 缓冲。
    private var mode: RecognitionMode = RecognitionMode.STREAMING_ONLY
    private var refinerClient: AsrInferenceClient? = null
    private var refinerReady = false
    private var pcmBuffer: ByteArrayOutputStream? = null
    // 最长保留 15s 音频（16k / 16bit / mono）：超出不再缓存，也跳过定稿。
    private val maxPcmBytes = 15L * 16000L * 2L

    override fun setCallbacks(
        onResult: (String) -> Unit,
        onPartialResult: ((String) -> Unit)?,
        onStateChange: (RecognitionState) -> Unit,
        onError: (String) -> Unit,
        onSegmentCommit: ((String) -> Unit)?
    ) {
        resultCallback = onResult
        partialResultCallback = onPartialResult
        stateCallback = onStateChange
        errorCallback = onError
        segmentCommitCallback = onSegmentCommit
    }

    override fun initialize(): Boolean {
        modelManager.ensureAssetsInstalled()
        if (!modelManager.isReady()) {
            Log.e(TAG, "TinyASR model not ready")
            return false
        }
        return try {
            val asr = modelManager.asrFile()!!.absolutePath
            val vad = modelManager.vadFile()!!.absolutePath
            val para = modelManager.paraFile()?.absolutePath ?: ""
            modelsHandle = TinyAsrNative.nativeLoadModels(asr, vad, para)
            if (modelsHandle == 0L) {
                Log.e(TAG, "nativeLoadModels returned 0")
                return false
            }
            mode = readMode()
            // 结合档：绑定 onnx service 供第二遍定稿；refiner 未装或绑定失败时降级为直通。
            if (mode == RecognitionMode.TWO_PASS) {
                val onnxManager = AsrModelManager(context)
                refinerReady = onnxManager.isRefinerInstalled()
                if (refinerReady) {
                    val client = AsrInferenceClient(context)
                    refinerReady = runBlocking { client.ensureBound() }
                    refinerClient = client
                }
            }
            initialized = true
            true
        } catch (e: Exception) {
            Log.e(TAG, "initialize failed", e)
            false
        }
    }

    override fun setContextBias(title: String?, description: String?, caption: String?, score: Float) {
        contextTitle = title
        contextDescription = description
        contextCaption = caption
        contextScore = score
    }

    private fun readMode(): RecognitionMode {
        val raw = PreferenceManager.getDefaultSharedPreferences(context)
            .getString(PREF_RECOGNITION_MODE, null)
        return RecognitionMode.decode(raw ?: RecognitionMode.STREAMING_ONLY.name)
    }

    override fun start(): Boolean {
        if (!initialized || modelsHandle == 0L) return false
        pcmBuffer = if (mode == RecognitionMode.TWO_PASS && refinerReady) ByteArrayOutputStream() else null
        committedText = ""
        return try {
            sessionHandle = TinyAsrNative.nativeStartSession(modelsHandle, LANG)
            if (sessionHandle != 0L) applyContextBias()
            sessionHandle != 0L
        } catch (e: Exception) {
            Log.e(TAG, "start failed", e)
            false
        }
    }

    /**
     * 会话建立后、首次 push 之前把上下文文本交给 Rust 侧做 BPE 偏置。
     * 偏置属于增强项，失败一律只记日志、不影响识别主流程。
     */
    private fun applyContextBias() {
        val title = contextTitle
        val description = contextDescription
        val caption = contextCaption
        if (title.isNullOrEmpty() && description.isNullOrEmpty() && caption.isNullOrEmpty()) return
        try {
            TinyAsrNative.nativeSetContext(sessionHandle, title, description, caption, contextScore)
        } catch (e: Throwable) {
            Log.w(TAG, "set_context failed", e)
        }
    }

    override fun processAudioChunk(buffer: ByteArray) {
        if (sessionHandle == 0L) return
        val buf = pcmBuffer
        if (buf != null && buf.size() < maxPcmBytes) {
            buf.write(buffer)
        }
        try {
            val events = TinyAsrNative.nativePush(sessionHandle, buffer) ?: return
            dispatchEvents(events)
        } catch (e: Exception) {
            Log.w(TAG, "push failed", e)
        }
    }

    override fun setKeepModelAlive(keepAlive: Boolean) {
        // 常驻策略由上层引擎管理，本后端不做特殊处理。
    }

    override fun stop() {
        if (sessionHandle == 0L) return
        val draft = try {
            val events = TinyAsrNative.nativeStop(sessionHandle)
            extractFinal(events)
        } catch (e: Exception) {
            Log.w(TAG, "stop failed", e)
            ""
        } finally {
            TinyAsrNative.nativeReleaseSession(sessionHandle)
            sessionHandle = 0L
        }
        // 流式过程中若已把 commit 段逐段固化上屏，finish 返回的就只是最后未定稿的一段：
        // 不能再交给定稿模型整段重听替换，否则会与已上屏文字重复。
        val alreadyCommitted = committedText
        val remaining = if (alreadyCommitted.isNotEmpty() && draft.startsWith(alreadyCommitted)) {
            // 兼容 finish 返回整个会话 committed words 的实现：去掉已上屏前缀。
            draft.substring(alreadyCommitted.length)
        } else {
            draft
        }
        val finalText = if (alreadyCommitted.isEmpty() && mode == RecognitionMode.TWO_PASS && refinerReady) {
            refineIfAvailable(draft)
        } else {
            remaining
        }
        pcmBuffer = null
        committedText = ""
        // 已走段定稿路径时，即使最后一段为空也要回调，让上层正常结束 finishing 流程。
        if (finalText.isNotEmpty() || alreadyCommitted.isNotEmpty()) {
            resultCallback?.invoke(finalText)
        }
        stateCallback?.invoke(RecognitionState.IDLE)
    }

    /**
     * 第一遍 TinyASR 初稿出完后，若已安装定稿模型，把整段 PCM 交给第二遍
     * SenseVoice 重听做整句替换。定稿为空 / 缺失 / 异常时一律回退初稿。
     */
    private fun refineIfAvailable(draft: String): String {
        if (draft.isEmpty()) return draft
        val refined = refineWholePcm()
        return refined.ifBlank { draft }
    }

    /** 直接用缓存的整段 PCM 跑非流式定稿模型，失败 / 为空返回空串。 */
    private fun refineWholePcm(): String {
        val manager = AsrModelManager(context)
        val refinerDir = manager.getRefinerModelDir() ?: return ""
        val pcm = pcmBuffer?.toByteArray()
        if (pcm == null || pcm.isEmpty() || pcm.size > maxPcmBytes) return ""
        return try {
            val refined = runBlocking { refinerClient?.refineAsr(refinerDir.absolutePath, pcm) ?: "" }
            if (refined.isNotBlank()) refined else ""
        } catch (e: Exception) {
            Log.w(TAG, "refine pass failed", e)
            ""
        }
    }

    override fun cancel() {
        if (sessionHandle != 0L) {
            TinyAsrNative.nativeReleaseSession(sessionHandle)
            sessionHandle = 0L
        }
        pcmBuffer = null
    }

    override fun release() {
        cancel()
        if (modelsHandle != 0L) {
            TinyAsrNative.nativeReleaseModels(modelsHandle)
            modelsHandle = 0L
        }
        refinerClient?.let { client ->
            try {
                runBlocking { client.releaseAsr() }
            } catch (_: Exception) {}
            client.unbind()
        }
        refinerClient = null
        refinerReady = false
        initialized = false
    }

    /**
     * 按事件数组顺序分发一次 push 的结果：
     * - commit：final words, appended —— 该段已定稿，立即交给上层固化上屏，
     *   之后的 partial 只属于新的一段；不这样做的话，新段 partial 会把还在
     *   composing 区里的上一段文字整体覆盖掉。
     * - partial：replace previous partial —— 覆盖式刷新当前 composing 区。
     * - replace：只在开启 tinypar 段落模型时于 finish 出现，输入法不启用该模型，忽略。
     * - eou：停顿判定，不需要上屏。
     */
    private fun dispatchEvents(events: String) {
        val arr = try {
            JSONArray(events)
        } catch (e: Exception) {
            return
        }
        for (i in 0 until arr.length()) {
            val ev = arr.optJSONObject(i) ?: continue
            when (ev.optString("type")) {
                "commit" -> {
                    val sb = StringBuilder()
                    appendWords(sb, ev.optJSONArray("words"))
                    val text = sb.toString()
                    if (text.isNotEmpty()) {
                        committedText += text
                        segmentCommitCallback?.invoke(text)
                    }
                }
                "partial" -> {
                    val sb = StringBuilder()
                    appendWords(sb, ev.optJSONArray("open"))
                    appendWords(sb, ev.optJSONArray("tail"))
                    partialResultCallback?.invoke(sb.toString())
                }
            }
        }
    }

    /** 解析 commit（定稿）事件：words 拼为最终文本。 */
    private fun extractFinal(events: String?): String {
        if (events.isNullOrEmpty()) return ""
        return try {
            val arr = JSONArray(events)
            val sb = StringBuilder()
            for (i in 0 until arr.length()) {
                val ev = arr.optJSONObject(i) ?: continue
                if (ev.optString("type") != "commit") continue
                appendWords(sb, ev.optJSONArray("words"))
            }
            sb.toString()
        } catch (e: Exception) {
            ""
        }
    }

    private fun appendWords(sb: StringBuilder, words: JSONArray?) {
        words ?: return
        for (j in 0 until words.length()) {
            val w = words.optJSONObject(j) ?: continue
            sb.append(w.optString("text"))
        }
    }
}
