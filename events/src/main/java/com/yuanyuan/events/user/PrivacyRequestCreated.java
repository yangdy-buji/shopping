package com.yuanyuan.events.user;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 隐私权利请求已验证并派发（user-events；隐私与合规“权利请求编排”第 3 步；一期收尾 A1，设计变更 iteration-4 #305）。
 * 订阅方：用户模块自身（执行 user 与 notification 的任务）、客服（cs 任务）、支付（payment 任务：已保存的支付方式与渠道客户，#398）、履约（fulfillment 任务：完工照片，iteration-5 #284），
 * 执行后经 PrivacyTaskApi.reportTask 回执。
 * 不带邮箱等明文个人信息：只带账号 id 与邮箱哈希（cs 按哈希匹配站外请求方联系方式）。bizNo = requestNo。
 *
 * @param type ACCESS / EXPORT / DELETE / CORRECT
 * @param action 派发给各模块的动作：EXPORT / DELETE / CORRECT
 * @param modules 本次需要执行并回执的模块（已登记为 PENDING 任务）
 */
public record PrivacyRequestCreated(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String requestNo,
        String type,
        String action,
        long userId,
        String emailHash,
        Instant dueAt,
        List<String> modules,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public PrivacyRequestCreated {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
