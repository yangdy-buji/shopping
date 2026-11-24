package com.yuanyuan.b2b.api;

/** 发布由谁触发：后台手动、内容变更去抖后自动、回滚。 */
public enum PublishTrigger {
    MANUAL,
    AUTO,
    ROLLBACK
}
