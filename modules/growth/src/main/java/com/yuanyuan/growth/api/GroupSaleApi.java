package com.yuanyuan.growth.api;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 微信群“群选”的买家侧（cn-#168）：小程序页按分享码取一期群选、计打开次数、看本群购买记录；下单后按分享码归到群。
 * 价格一律是商品现价，不存在群专享价。
 */
public interface GroupSaleApi {

    /** 快递。 */
    String EXPRESS = "EXPRESS";

    /** 到店自提。 */
    String PICKUP = "PICKUP";

    /** 同城即时配送（cn-#170）；卖家勾了才开放。 */
    String INSTANT = "INSTANT";

    /** 分享码对应的群选；码不存在或还没发布抛 GRW_GROUP_SALE_NOT_FOUND。已结束的照常返回，{@code open = false}。 */
    GroupSalePage page(String code);

    /**
     * 按卖家设的配送方式检查这次结算选的方式（cn-#169），不允许抛 GRW_GROUP_SALE_EXPRESS_ONLY / GRW_GROUP_SALE_PICKUP_ONLY /
     * GRW_GROUP_SALE_MODE_UNAVAILABLE。
     * 码无效时忽略，同 {@link #attributeOrders}。
     *
     * @param mode {@link #EXPRESS} / {@link #PICKUP} / {@link #INSTANT}
     */
    void requireDeliveryMode(String code, String mode);

    /** 计一次打开；码不存在或还没发布时忽略。 */
    void recordOpen(String code);

    /** 本群的购买记录：只算已付款、没退完的订单，不含买家身份；最新的在前。 */
    PurchaseRecords records(String code, int limit);

    /** 把刚提交的子单归到分享码对应的群；码无效时忽略，重复调用只记一次。 */
    void attributeOrders(String code, String parentOrderNo, List<String> orderNos);

    /**
     * @param open 还能下单（已发布且没到截止时间）
     * @param cardImageUrl 分享卡片图（5:4）
     * @param items 第一件是主推，其余为“一起带走”：先是这期选的，再是同一个群里其他没截止的群选商品（最多 12 件，只要有货的）
     * @param deliveryModes 卖家开放的配送方式，至少一种（{@link #EXPRESS}、{@link #PICKUP}、{@link #INSTANT}）
     */
    record GroupSalePage(
            String code,
            String title,
            Instant endsAt,
            boolean open,
            String cardImageUrl,
            List<GroupSaleItem> items,
            List<String> deliveryModes) {}

    /**
     * @param price 同款有货规格里最低的现价；不可售时可能为空
     * @param strikePrice 划线价，没有为空
     * @param priceVaries 同款各规格（颜色、尺寸各是一个商品 id）价格不同，页面在价格后写“起”
     * @param offerId {@code price} 对应的在售商品 id，只有一个规格时可直接下单
     * @param singleOffer 整款只有一个在售规格；false 时要先选规格
     * @param available 至少一个规格在售且有货
     */
    record GroupSaleItem(
            long productId,
            long familyId,
            String title,
            String imageUrl,
            Money price,
            Money strikePrice,
            boolean priceVaries,
            Long offerId,
            boolean singleOffer,
            boolean available) {}

    /** @param total 本群购买记录总数 */
    record PurchaseRecords(long total, List<PurchaseRecord> records) {}

    /** @param seq 本群第几笔，从 1 开始 */
    record PurchaseRecord(long seq, Instant paidAt, List<PurchasedItem> items) {}

    record PurchasedItem(String title, BigDecimal quantity) {}
}
