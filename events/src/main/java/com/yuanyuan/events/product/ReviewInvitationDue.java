package com.yuanyuan.events.product;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 邀评邮件到期（review-events；通知与统计 §2 REVIEW_INVITATION；迭代 5 切片 5B）。订阅方：通知（发邀评邮件）。
 * 设计为每行一个事件（userId、itemId、productId）；“每单最多 1 封”，改为每个子单一个事件、带该单可评价的行（变更 iteration-5 #43）。
 * 不带邮箱等个人信息；商品标题用于邮件正文（通知模块不能调用商品模块）。bizNo = orderNo。
 *
 * @param alreadyReviewed 该单的商品款都已有本人的主评：邮件改为“更新评价”文案
 * @param optOutToken “不再邀请评价”一键链接的签名令牌（只能用于退出邀评，不是个人信息）
 */
public record ReviewInvitationDue(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long userId,
        String orderNo,
        List<Item> items,
        boolean alreadyReviewed,
        String optOutToken,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 邀评资格表没有业务身份列、商品模块不能调交易，业务身份暂为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #74）；紧凑构造器把 null 归一为空串。 */
    public ReviewInvitationDue {
        bizCode = bizCode == null ? "" : bizCode;
    }

    public record Item(long itemId, long productId, String title) {}
}
