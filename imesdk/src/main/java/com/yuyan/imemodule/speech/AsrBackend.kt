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
    
    fun initialize(): Boolean
    fun start(): Boolean
    fun processAudioChunk(buffer: ByteArray)
    fun setKeepModelAlive(keepAlive: Boolean) {}
    fun stop()
    fun cancel()
    fun release()
    fun isAvailable(): Boolean = true
}
