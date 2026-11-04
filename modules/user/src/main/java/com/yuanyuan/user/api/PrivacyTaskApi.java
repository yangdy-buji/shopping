package com.yuanyuan.user.api;

/**
 * 隐私请求任务回执（隐私与合规“权利请求编排”；一期收尾 A1，设计变更 iteration-4 #305、#306）。
 * 调用方：客服、支付、商品（评价）、履约（完工照片）模块（消费 PrivacyRequestCreated 执行 cs / payment 任务后回执；payment 为一期收尾切片 F #398）。user 与 notification 的任务由用户模块自己执行并回执。
 * 幂等键 requestNo + module + action；已是终态（DONE / NOT_APPLICABLE）的任务不再改写。全部任务结清后自动完成请求并发完成通知。
 */
public interface PrivacyTaskApi {

    void reportTask(PrivacyTaskReport report);

    /** 动作：EXPORT（访问 / 导出）、DELETE（删除或匿名化）、CORRECT（更正）。 */
    enum TaskAction {
        EXPORT,
        DELETE,
        CORRECT
    }

    enum TaskStatus {
        PENDING,
        DONE,
        FAILED,
        NOT_APPLICABLE
    }

    /**
     * @param module 模块 id（user / notification / cs / payment / product / fulfillment）
     * @param retainedReason 按法定留存、安全例外或法律保留未删除部分的说明（英文，进入回执；不含个人信息）
     * @param affectedRows 处理条数
     * @param error FAILED 时的错误摘要（不含个人信息）
     */
    record PrivacyTaskReport(
            String requestNo,
            String module,
            TaskAction action,
            TaskStatus status,
            String retainedReason,
            int affectedRows,
            String error) {}
}
