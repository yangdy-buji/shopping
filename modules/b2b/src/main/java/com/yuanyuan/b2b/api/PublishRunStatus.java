package com.yuanyuan.b2b.api;

/** 发布记录状态：BUILDING（排队或构建中）→ WAITING_LIVE（快照已发布、等站点上线）→ LIVE；任一步失败 FAILED；内容没变 SKIPPED。 */
public enum PublishRunStatus {
    BUILDING,
    WAITING_LIVE,
    LIVE,
    FAILED,
    SKIPPED
}
