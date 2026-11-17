package com.yuanyuan.config.api;

import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.spi.BizIdentity;
import java.util.List;

/**
 * 业务身份注册表与解析器（工程与规范“商业能力 SPI 与业务身份规范”§业务身份规范；平台 SPI 计划 A2，变更 platform-spi #4–#8）。
 * 页面与接口不各算各的，统一经 {@link #resolve}。读 30 秒进程内快照，后台改动最迟 30 秒生效。
 */
public interface BizIdentityApi {

    /**
     * 按商家与履约形态算出业务身份，用于新业务（下单、加购等）；已有单据用单据上记录的 {@code biz_code}，不重新解析。
     *
     * <p>规则：商家段 {@code seller_id = 1} 为 {@code self}，其余为 {@code s<id>}；业务形态段 VOUCHER 为 {@code voucher}、CREDENTIAL 为
     * {@code credential}、发货节点为 {@link ShipNodeType#SUPPLIER} 时为 {@code dropship}（券与凭证优先），其余不加段；站点与模式固定
     * {@code vsmall.2c}。算出的编码未登记时逐级取父编码直到命中。
     *
     * @param fulfillmentType 为空按实物
     * @param shipNodeType 发货节点类型，未知或不涉及发货时传 {@code null}
     * @throws com.yuanyuan.common.BizException {@link ConfigError#CONFIG_BIZ_IDENTITY_DISABLED}：命中的身份已停用（不能再产生新订单）
     */
    BizIdentity resolve(long sellerId, FulfillmentType fulfillmentType, ShipNodeType shipNodeType);

    /** 编码是否已登记（不论状态）。 */
    boolean exists(String code);

    /** 全部业务身份，按编码的层级（根在前）与编码排序。 */
    List<BizIdentityView> list();
}
