package com.yuanyuan.spi.trend;

/**
 * 配额模型：平台据此安排调用量，提供方每次外部调用前按它 {@code ctx.budget().acquire(...)}。
 *
 * @param unitsPerCall 一次调用的单位成本（如 YouTube search.list 100 单位；不同操作成本不同时取最贵的一项，细分在提供方的 acquire 里）
 * @param dailyUnits 每日上限（0 表示不限）
 * @param maxKeywordsPerVerify 一次 {@link VerifyPort#verify} 最多带几个关键词（至少 1）
 * @param maxDiscoverPages 一次发现最多翻几页（至少 1；平台到此即停，TCK 校验分页能在此之内结束）
 */
public record QuotaModel(long unitsPerCall, long dailyUnits, int maxKeywordsPerVerify, int maxDiscoverPages) {

    public QuotaModel {
        if (unitsPerCall < 0 || dailyUnits < 0) {
            throw new IllegalArgumentException("quota units must not be negative");
        }
        if (maxKeywordsPerVerify < 1 || maxDiscoverPages < 1) {
            throw new IllegalArgumentException("maxKeywordsPerVerify and maxDiscoverPages must be positive");
        }
    }

    /** 任务卡的形状：单次关键词上限 10、发现最多 10 页。 */
    public QuotaModel(long unitsPerCall, long dailyUnits) {
        this(unitsPerCall, dailyUnits, 10, 10);
    }

    /** 不计配额（自有数据、人工导入）。 */
    public static QuotaModel unmetered() {
        return new QuotaModel(0, 0, 50, 10);
    }
}
