package com.androidagent.engine

/**
 * 工具调用轮次策略纯逻辑（JVM 可单测）：
 *  - maxRounds <= 0 表示不限制（无限循环，仅靠模型返回无工具调用 / finishReason=stop 结束）；
 *  - maxRounds > 0 保持现有语义：0..maxRounds+1 轮，到第 maxRounds 轮注入一次告警。
 */
object ToolRoundPolicy {

    const val TOOL_LIMIT_WARNING =
        "本轮已达到工具调用次数上限，请不要再调用工具，直接根据已有结果报告当前进度、总结完成情况，然后停止调用。"

    fun isUnlimited(maxRounds: Int): Boolean = maxRounds <= 0

    /** 是否允许进入该轮（round 从 0 开始）。 */
    fun canRunRound(maxRounds: Int, round: Int): Boolean =
        isUnlimited(maxRounds) || round <= maxRounds + 1

    /** 是否应在该轮工具执行后注入「达到上限」告警（0 = 不限制永不告警）。 */
    fun shouldWarnRoundLimit(maxRounds: Int, round: Int): Boolean =
        !isUnlimited(maxRounds) && round == maxRounds

    /** 思考熔断后是否还能再来一轮。 */
    fun canRetryAfterThinking(maxRounds: Int, round: Int): Boolean =
        isUnlimited(maxRounds) || round < maxRounds + 1
}
