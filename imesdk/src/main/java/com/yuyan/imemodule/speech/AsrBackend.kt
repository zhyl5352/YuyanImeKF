package com.yuyan.imemodule.speech

interface AsrBackend {
    val name: String
    
    /**
     * [onSegmentCommit] 是流式引擎在停顿/断句处发出的「段定稿」回调：
     * 该段文字已经不会再变，上层应立即结束 composing 并固化上屏，
     * 之后收到的 partial 只属于新的一段。没有增量定稿语义的后端忽略即可。
     */
    fun setCallbacks(
        onResult: (String) -> Unit,
        onPartialResult: ((String) -> Unit)? = null,
        onStateChange: (RecognitionState) -> Unit,
        onError: (String) -> Unit,
        onSegmentCommit: ((String) -> Unit)? = null
    )
    
    /**
     * 会话上下文偏置：把输入框已输入文字、联系人/聊天标题等喂给支持 biasing 的引擎，
     * 提升人名、专名、生僻词的识别准确率。无此能力的后端忽略即可。
     * [title] 优先级最高；任一参数可为 null/空，score <= 0 使用引擎默认值。
     * 应在 [start] 之前设置，仅对下一次会话生效。
     */
    fun setContextBias(title: String?, description: String?, caption: String?, score: Float = 0f) {}

    fun initialize(): Boolean
    fun start(): Boolean
    fun processAudioChunk(buffer: ByteArray)
    fun setKeepModelAlive(keepAlive: Boolean) {}
    fun stop()
    fun cancel()
    fun release()
    fun isAvailable(): Boolean = true
}
