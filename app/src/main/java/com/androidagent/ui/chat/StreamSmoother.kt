package com.androidagent.ui.chat

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 流式打字机平滑取片（对齐 kelivo-agent 的 `_StreamSmoothState`）：
 *  - 每拍（50ms）只露出 backlog 的一部分，按 backlog 分段决定速率：
 *      backlog <= minCount(2)       → 直接追平
 *      backlog <  baseCount(40)     → 速率随 backlog 线性减小（慢起逐字）
 *      baseCount..maxCount(240)     → 速率从 pickRate(0.1) 线性升到 0.5
 *      backlog >= maxCount          → rate = max((backlog - baseCount) / backlog, pickRate)，基本贴齐
 *  - 对最近 moveAverageLength(10) 拍的取片量取滑动平均，避免输出速度抖动
 *  - 所有结果都 clamp 到 target 长度，不会越界（此前 nextShown 在 lag=1/2 时越界闪退）
 *
 * 非线程安全：调用方需在同一把锁内 append / clear / advance / flush / visible。
 */
internal class StreamSmoother(
    private val minCount: Int = 2,
    private val baseCount: Int = 40,
    private val maxCount: Int = 240,
    private val pickRate: Double = 0.1,
    private val moveAverageLength: Int = 10,
) {
    private val buf = StringBuilder()
    private var shown = 0
    private val recentPickCounts = ArrayDeque<Int>()

    val length: Int get() = buf.length
    val shownLength: Int get() = shown

    fun append(delta: String) {
        if (delta.isNotEmpty()) buf.append(delta)
    }

    fun clear() {
        buf.setLength(0)
        shown = 0
        recentPickCounts.clear()
    }

    /** 推进一拍；返回是否有新字符露出 */
    fun advance(): Boolean {
        val target = buf.length
        if (shown >= target) {
            // 缓冲被清空过等情况：把进度对齐到目标长度
            if (shown > target) shown = target
            return false
        }
        val backlog = target - shown
        val pick = nextPickCount(backlog)
        shown = (shown + pick).coerceAtMost(target)
        return true
    }

    /** 直接贴齐目标（收尾/清理时用），返回是否发生变化 */
    fun flush(): Boolean {
        val target = buf.length
        if (shown == target) return false
        shown = target
        recentPickCounts.clear()
        return true
    }

    /** 当前应展示的内容（始终是 target 的前缀，长度 = [shownLength]） */
    fun visible(): String = buf.substring(0, shown.coerceIn(0, buf.length))

    private fun nextPickCount(backlog: Int): Int {
        if (backlog <= minCount) return backlog
        val raw = rawPickCount(backlog)
        recentPickCounts.addLast(raw)
        while (recentPickCounts.size > moveAverageLength) recentPickCounts.removeFirst()
        val average = recentPickCounts.average().roundToInt()
        return average.coerceIn(minCount, backlog)
    }

    private fun rawPickCount(backlog: Int): Int {
        if (backlog <= minCount) return backlog
        val rate = when {
            backlog < baseCount -> pickRate * backlog / baseCount
            backlog >= maxCount -> max((backlog - baseCount).toDouble() / backlog, pickRate)
            else -> {
                val t = (backlog - baseCount).toDouble() / (maxCount - baseCount)
                pickRate + (0.5 - pickRate) * t
            }
        }
        return max(minCount, (backlog * rate).roundToInt())
    }
}
