package com.yuanyuan.trade.api;

import com.yuanyuan.common.Quantity;
import java.util.List;
import java.util.Map;

/**
 * 购物车页的类型化操作（专题“结算页与购物车组件化协议”§6）。设计子包 trade.api.cart.action 并入 api，子类型嵌套在本接口内，
 * 与 {@link CheckoutAction} 的同名操作（ChangeQty、ChangeSku、ChangeLineAttrs、SetField）以外层类型区分（变更 #23）。
 *
 * <p>JSON 判别字段 type 与 {@link #type()} 一致（如 CHANGE_QTY）；Jackson 多态映射由 web-buyer 完成，api 不依赖 Jackson。
 * 一批操作在一个本地事务内按顺序执行（游客购物车用 Lua），全部成功才生效。
 */
public sealed interface CartAction {

    /** JSON 判别值。 */
    String type();

    /** SELECT */
    record Select(List<String> lineKeys) implements CartAction {
        public String type() {
            return "SELECT";
        }
    }

    /** UNSELECT */
    record Unselect(List<String> lineKeys) implements CartAction {
        public String type() {
            return "UNSELECT";
        }
    }

    /** SELECT_SHOP */
    record SelectShop(long sellerId, boolean selected) implements CartAction {
        public String type() {
            return "SELECT_SHOP";
        }
    }

    /** SELECT_ALL */
    record SelectAll(boolean selected) implements CartAction {
        public String type() {
            return "SELECT_ALL";
        }
    }

    /** CHANGE_QTY：超可售量或限购按上限调整，记入 adjustments（QTY_CAPPED_STOCK / QTY_CAPPED_LIMIT）。 */
    record ChangeQty(String lineKey, Quantity quantity) implements CartAction {
        public String type() {
            return "CHANGE_QTY";
        }
    }

    /** CHANGE_SKU：只限同产品族；目标规格已在购物车则合并（MERGED）。 */
    record ChangeSku(String lineKey, long newOfferId) implements CartAction {
        public String type() {
            return "CHANGE_SKU";
        }
    }

    /** CHANGE_SERVICES：整体替换可选服务；互斥组留后者，不属于该商品或依赖不满足的去掉并记 SERVICE_DROPPED；撞上同服务组合的行合并数量。 */
    record ChangeServices(String lineKey, List<Long> serviceOfferIds) implements CartAction {
        public String type() {
            return "CHANGE_SERVICES";
        }
    }

    /** CHANGE_LINE_ATTRS：改行参数并重算 attr_key，撞键合并数量；校验同加购（LineAttrs）。 */
    record ChangeLineAttrs(String lineKey, Map<String, String> extAttrs) implements CartAction {
        public String type() {
            return "CHANGE_LINE_ATTRS";
        }
    }

    /** REMOVE */
    record Remove(List<String> lineKeys) implements CartAction {
        public String type() {
            return "REMOVE";
        }
    }

    /** CLEAR_INVALID */
    record ClearInvalid() implements CartAction {
        public String type() {
            return "CLEAR_INVALID";
        }
    }

    /** SET_FIELD：path 为 cartAttrs.{code} / sellerAttrs.{sellerId}.{code}，空串表示删除；按 checkout_field_whitelist 校验。 */
    record SetField(String path, String value) implements CartAction {
        public String type() {
            return "SET_FIELD";
        }
    }
}
