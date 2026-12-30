package com.yuanyuan.fulfillment.domain;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.function.IntUnaryOperator;
import java.util.function.Predicate;

/**
 * 发货单号与包裹号：前缀 + 站点业务日 + 6 位随机数字，与订单号同一格式（变更 iteration-5 #1077）。
 *
 * <p>已被占用就换一个；查重与写入之间的并发相撞由表上的唯一索引兜底。数字段保持 12 位：13–19 位数字会被个人信息掩码当成卡号候选。
 */
public final class ShortNumbers {

    /** 单日 10 万单时单次撞号概率约 10%，连续 20 次都撞可以忽略。 */
    static final int MAX_ATTEMPTS = 20;

    static final int RANDOM_BOUND = 1_000_000;

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyMMdd");

    private ShortNumbers() {}

    /** @param random 入参为上界（不含），返回 0 起的随机数 */
    public static String next(String prefix, LocalDate day, IntUnaryOperator random, Predicate<String> taken) {
        for (int i = 0; i < MAX_ATTEMPTS; i++) {
            String no = prefix + DAY.format(day) + "%06d".formatted(random.applyAsInt(RANDOM_BOUND));
            if (!taken.test(no)) {
                return no;
            }
        }
        throw new IllegalStateException("no free %s number after %d attempts".formatted(prefix, MAX_ATTEMPTS));
    }
}
