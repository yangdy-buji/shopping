package com.yuanyuan.growth.api;

/**
 * 帖子（创意）状态：DRAFT → IN_REVIEW（提交审核，自动检查通过）→ APPROVED（审核通过）→ SCHEDULED（已写发布队列）→ PUBLISHED / FAILED（G3）；
 * 驳回回到 DRAFT；审核通过后再编辑也回到 DRAFT（撤出发布队列，须重新审核）；ARCHIVED 归档；PAUSED 商品不可售暂停（G4）。
 */
public enum PostStatus {
    DRAFT,
    IN_REVIEW,
    APPROVED,
    SCHEDULED,
    PUBLISHED,
    FAILED,
    ARCHIVED,
    PAUSED;

    /** 已在发布队列或已发出：编辑会撤出队列、回到草稿。 */
    public boolean approved() {
        return this == APPROVED || this == SCHEDULED;
    }

    /** 还能编辑（草稿、审核中，或审核通过后撤回重审）。 */
    public boolean editable() {
        return this == DRAFT || this == IN_REVIEW || this == APPROVED || this == SCHEDULED || this == PAUSED;
    }
}
