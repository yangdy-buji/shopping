package com.yuanyuan.selection.application;

/** 选品动作在收件箱里的对象（试运行的 target；业务页面按它查「已提交、待批准」的条目，平台 SPI 计划 AGW）。 */
public final class DecisionTargets {

    private DecisionTargets() {}

    /** {@code listing.publish}：候选。 */
    public static String candidate(long candidateId) {
        return "candidate:" + candidateId;
    }

    /** {@code listing.delist}：复盘卡片。 */
    public static String review(long reviewId) {
        return "review:" + reviewId;
    }

    /** {@code listing.retitle}：商品（每个商品每周的限额按它计数）。 */
    public static String product(long productId) {
        return "product:" + productId;
    }
}
