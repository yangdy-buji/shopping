package com.yuanyuan.agent.domain;

import com.yuanyuan.spi.ai.Usage;
import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 按用量与单价算花费（美元，6 位小数，四舍五入）。单价为每百万 token 美元。
 *
 * @param input 未命中缓存的输入
 * @param output 输出
 * @param cacheRead 缓存读取
 * @param cacheWrite 缓存写入
 */
public record AiPricing(BigDecimal input, BigDecimal output, BigDecimal cacheRead, BigDecimal cacheWrite) {

    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000);
    public static final int SCALE = 6;

    public BigDecimal cost(Usage u, BigDecimal multiplier) {
        BigDecimal raw = input.multiply(BigDecimal.valueOf(u.inputTokens()))
                .add(output.multiply(BigDecimal.valueOf(u.outputTokens())))
                .add(cacheRead.multiply(BigDecimal.valueOf(u.cacheReadTokens())))
                .add(cacheWrite.multiply(BigDecimal.valueOf(u.cacheWriteTokens())));
        return raw.multiply(multiplier).divide(MILLION, SCALE, RoundingMode.HALF_UP);
    }

    /** 预检用的输入预估：按 4 字符 ≈ 1 token 计输入（输出未知，不计；见设计变更 platform-spi #506）。 */
    public BigDecimal estimateInput(int characters, BigDecimal multiplier) {
        long tokens = (characters + 3L) / 4;
        return input.multiply(BigDecimal.valueOf(tokens))
                .multiply(multiplier)
                .divide(MILLION, SCALE, RoundingMode.HALF_UP);
    }

    /** 逐项取较大者（未知模型按表内最高价计）。 */
    public AiPricing max(AiPricing o) {
        return new AiPricing(
                input.max(o.input), output.max(o.output), cacheRead.max(o.cacheRead), cacheWrite.max(o.cacheWrite));
    }
}
