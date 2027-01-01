package com.yuanyuan.growth.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/** 微信群“群选”的后台管理（cn-#168）：新建、改、发布、结束，按群加分享码、看各群的打开与下单。 */
public interface GroupSaleAdminApi {

    int MIN_ITEMS = 1;
    int MAX_ITEMS = 8;

    /** 最近的在前，最多 200 期。 */
    List<GroupSaleSummary> list();

    GroupSaleDetail get(long saleId);

    /** 存草稿；商品件数与是否在售到发布时才校验。 */
    GroupSaleDetail create(SaveGroupSaleCommand cmd);

    /** 草稿与进行中的都能改；进行中的改完仍须满足发布条件。已结束的不能改。 */
    GroupSaleDetail update(long saleId, int expectedVersion, SaveGroupSaleCommand cmd);

    /** 发布：1–8 件商品都在售、有卡片图、截止时间在将来、至少一个群；不满足抛 GRW_GROUP_SALE_NOT_READY。 */
    GroupSaleDetail publish(long saleId, int expectedVersion);

    /** 提前结束，不能恢复。 */
    GroupSaleDetail end(long saleId, int expectedVersion);

    /** 加一个群并生成分享码；同一期群名不能重复。 */
    GroupSaleDetail addChannel(long saleId, String name);

    /**
     * @param productIds 第一件是主推
     * @param cardImageUrl 分享卡片图，须是本站上传的图片
     * @param deliveryModes 开放的配送方式；为空时新建按全部开放、修改时不变
     */
    record SaveGroupSaleCommand(
            String title,
            String messageText,
            Instant endsAt,
            List<Long> productIds,
            String cardImageUrl,
            long operatorId,
            List<String> deliveryModes) {}

    /** @param status DRAFT / PUBLISHED / ENDED（过了截止时间的按 ENDED） */
    record GroupSaleSummary(
            long saleId, String title, Instant endsAt, String status, int itemCount, GroupSaleStats stats) {}

    /** @param cardStale 生成卡片图之后商品或价格变了，图上的价格可能不对 */
    record GroupSaleDetail(
            long saleId,
            String title,
            String messageText,
            Instant endsAt,
            String status,
            String cardImageUrl,
            boolean cardStale,
            int version,
            Instant publishedAt,
            List<GroupSaleApi.GroupSaleItem> items,
            List<GroupSaleChannel> channels,
            List<String> deliveryModes) {}

    record GroupSaleChannel(long channelId, String code, String name, GroupSaleStats stats) {}

    /**
     * @param opens 打开次数（不去重）
     * @param orders 已付款且没全额退款的订单数（同一次下单拆成几张子单算一单）
     * @param sales 实付减退款
     */
    record GroupSaleStats(long opens, long orders, Money sales) {}
}
