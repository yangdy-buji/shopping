package com.yuanyuan.b2b.api;

/** 站点发布失败的分类。retryable：同样的内容过一会儿自动再试可能成功；否则等下一次修改（或人工重试）。 */
public enum PublishFailCode {
    /** 没有启用且完整的类目。 */
    EMPTY_CATEGORIES(false),
    /** 没有可上站的商品。 */
    EMPTY_LISTINGS(false),
    /** 图片读不到或超过大小。 */
    MEDIA_UNAVAILABLE(true),
    /** 图片真实类型不是 webp / jpg / png。 */
    MEDIA_INVALID(false),
    /** 快照不符合站点契约。 */
    INVALID_SNAPSHOT(false),
    /** 站点存储（R2）读写失败。 */
    STORAGE_FAILED(true),
    /** latest.json 已更新，但触发站点构建多次失败。 */
    HOOK_FAILED(true),
    /** 构建超过时限。 */
    BUILD_TIMEOUT(true),
    /** 进程中断留下的未完成发布。 */
    INTERRUPTED(true),
    /** 补触发过一次构建，到时限站点仍不是这个版本。 */
    NOT_LIVE(false),
    /** 回滚目标的快照不存在。 */
    SNAPSHOT_MISSING(false),
    /** 回滚目标里有已封禁的产品。 */
    ROLLBACK_BLOCKED_PRODUCT(false),
    /** 回滚目标涉及哪些产品不清楚，或产品已查不到，无法确认没有封禁的。 */
    ROLLBACK_PRODUCTS_UNKNOWN(false),
    /** 没有失败，是跳过的原因：站点停在回滚版本而回滚时没记下库里的内容，分不清是不是新修改；修改没发出去，等人工决定。 */
    ROLLED_BACK_HASH_UNKNOWN(false),
    /** 等待上线期间有更新的发布出去了；不告警。 */
    SUPERSEDED(false),
    /** 排队期间开关被关闭或配置被撤；不告警。 */
    DISABLED(false),
    INTERNAL_ERROR(true);

    private final boolean retryable;

    PublishFailCode(boolean retryable) {
        this.retryable = retryable;
    }

    public boolean retryable() {
        return retryable;
    }

    /** 没有可上站的内容。 */
    public boolean empty() {
        return this == EMPTY_CATEGORIES || this == EMPTY_LISTINGS;
    }

    public boolean alerts() {
        return this != SUPERSEDED && this != DISABLED;
    }
}
