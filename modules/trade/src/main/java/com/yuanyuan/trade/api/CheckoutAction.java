package com.yuanyuan.trade.api;

import com.yuanyuan.common.Quantity;
import java.util.List;
import java.util.Map;

/**
 * 结算页的类型化操作（专题“结算页与购物车组件化协议”§4.2）。设计子包 trade.api.checkout.action 并入 api，子类型嵌套在本接口内，
 * 与 {@link CartAction} 的同名操作以外层类型区分（变更 #23）。新增一种操作 = 新增一个子类型 + 一个处理器 + 前端组件，CheckoutApi 签名不变。
 *
 * <p>JSON 判别字段 type 与 {@link #type()} 一致；Jackson 多态映射由 web-buyer 完成。重算范围（NONE / PRICE / FULL）见各子类型注释。
 * 未开放的操作（买赠 N 选 M）返回 CHECKOUT_ACTION_UNSUPPORTED。
 */
public sealed interface CheckoutAction {

    /** JSON 判别值。 */
    String type();

    /** CHANGE_QTY（FULL）：按可售量、限购剩余与行数上限截断，记 QTY_CAPPED。 */
    record ChangeQty(String lineKey, Quantity quantity) implements CheckoutAction {
        public String type() {
            return "CHANGE_QTY";
        }
    }

    /** CHANGE_SKU（FULL）：只限同产品族；目标规格已在会话中则合并（MERGED）；lineKey 不变；不回写购物车。 */
    record ChangeSku(String lineKey, long newOfferId) implements CheckoutAction {
        public String type() {
            return "CHANGE_SKU";
        }
    }

    /** REMOVE_LINE（FULL）：至少保留一行。 */
    record RemoveLine(String lineKey) implements CheckoutAction {
        public String type() {
            return "REMOVE_LINE";
        }
    }

    /** CHANGE_LINE_ATTRS（FULL）：按 ext_definition 校验（LineAttrs），只改会话、不回写购物车。 */
    record ChangeLineAttrs(String lineKey, Map<String, String> extAttrs) implements CheckoutAction {
        public String type() {
            return "CHANGE_LINE_ATTRS";
        }
    }

    /** SET_ADDRESS（FULL）：校验地址属于本人与可配送；不可用的配送方式恢复默认。address 预留给钱包快捷结算，一期为空。 */
    record SetAddress(Long addressId, AddressValue address) implements CheckoutAction {
        public String type() {
            return "SET_ADDRESS";
        }
    }

    /** 地址值（预留：钱包快捷结算回传）。 */
    record AddressValue(
            String name,
            String phone,
            String line1,
            String line2,
            String city,
            String state,
            String zip,
            String country) {
        @Override
        public String toString() {
            return "AddressValue[state=" + state + ", country=" + country + "]";
        }
    }

    /** SET_SHIPPING（FULL）：method 为 STANDARD / EXPEDITED，校验该分组可选的配送方式。 */
    record SetShipping(String groupKey, String method) implements CheckoutAction {
        public String type() {
            return "SET_SHIPPING";
        }
    }

    /**
     * SET_FULFILL_MODE（FULL，cn-#144）：在快递、到店自提与同城即时配送（cn-#170）之间切换。
     *
     * @param mode DELIVERY / PICKUP / INSTANT
     * @param storeId 自提门店；为空取页面给出的那一家
     */
    record SetFulfillMode(String mode, Long storeId) implements CheckoutAction {
        public static final String DELIVERY = "DELIVERY";
        public static final String PICKUP = "PICKUP";
        public static final String INSTANT = "INSTANT";

        public String type() {
            return "SET_FULFILL_MODE";
        }
    }

    /** SET_PICKUP_CONTACT（FULL，cn-#144）：取货人姓名与手机号。 */
    record SetPickupContact(String name, String phone) implements CheckoutAction {
        public String type() {
            return "SET_PICKUP_CONTACT";
        }

        @Override
        public String toString() {
            return "SetPickupContact[***]";
        }
    }

    /** APPLY_COUPON（PRICE，迭代 3）。 */
    record ApplyCoupon(long couponId) implements CheckoutAction {
        public String type() {
            return "APPLY_COUPON";
        }
    }

    /** REMOVE_COUPON（PRICE，迭代 3）。 */
    record RemoveCoupon(long couponId) implements CheckoutAction {
        public String type() {
            return "REMOVE_COUPON";
        }
    }

    /** SET_COUPON_MODE（PRICE，迭代 3）：AUTO / NONE。 */
    record SetCouponMode(CouponMode mode) implements CheckoutAction {
        public String type() {
            return "SET_COUPON_MODE";
        }
    }

    /** APPLY_PROMO_CODE（PRICE）：调营销 quote 只校验，不占用；迭代 2 为 SPI 桩（总是无效码提示）。 */
    record ApplyPromoCode(String code) implements CheckoutAction {
        public String type() {
            return "APPLY_PROMO_CODE";
        }
    }

    /** REMOVE_PROMO_CODE（PRICE）。 */
    record RemovePromoCode(String code) implements CheckoutAction {
        public String type() {
            return "REMOVE_PROMO_CODE";
        }
    }

    /** SELECT_GIFT（FULL，迭代 3）：按 N 选 M 规则校验候选。 */
    record SelectGift(long promotionId, List<Long> giftOfferIds) implements CheckoutAction {
        public String type() {
            return "SELECT_GIFT";
        }
    }

    /** TOGGLE_SERVICE（FULL）：校验服务属于该 offer；互斥组内只留一个，取消送装一体时释放其时段。 */
    record ToggleService(String lineKey, long serviceOfferId, boolean selected) implements CheckoutAction {
        public String type() {
            return "TOGGLE_SERVICE";
        }
    }

    /** HOLD_SLOT（PRICE，变更 iteration-5 #122）：调履约 holdSlot（键 = sid + 服务行键，15 分钟），换时段同键替换。 */
    record HoldSlot(String serviceLineKey, long slotId) implements CheckoutAction {
        public String type() {
            return "HOLD_SLOT";
        }
    }

    /** SET_FIELD（NONE）：路径须在 checkout_field_whitelist 内（orderAttrs.* / groupAttrs.{groupKey}.*），空串表示清空。 */
    record SetField(String path, String value) implements CheckoutAction {
        public String type() {
            return "SET_FIELD";
        }
    }
}
