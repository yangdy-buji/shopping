package com.yuanyuan.config.api;

import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.config.domain.BizIdentityRules;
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
     * {@code credential}、发货节点为 {@link ShipNodeType#SUPPLIER} 时为 {@code dropship}（券与凭证优先），其余不加段；站点与模式为本部署的
     * 站点身份（{@code shop.biz.site-identity}，美国站 {@code vsmall.2c}）。算出的编码未登记时逐级取父编码直到命中。
     *
     * @param fulfillmentType 为空按实物
     * @param shipNodeType 发货节点类型，未知或不涉及发货时传 {@code null}
     * @throws com.yuanyuan.common.BizException {@link ConfigError#CONFIG_BIZ_IDENTITY_DISABLED}：命中的身份已停用（不能再产生新订单）
     */
    BizIdentity resolve(long sellerId, FulfillmentType fulfillmentType, ShipNodeType shipNodeType);

    /**
     * 业务扩展调用（{@code ExtensionExecutor}）用的业务身份（平台 SPI 计划 R3）：有单据时取单据上记录的 {@code biz_code}；还没有单据（加购、结算、
     * 上架、详情页）或存量单据为空时，按与 {@link #resolve} 相同的规则拼出编码（不看注册表、不因停用拒绝：只用来沿身份链选实现，未登记的段查找时
     * 自然回落到父身份，行为与 R3 之前一致）。商家未知（{@code sellerId <= 0}）时为站点身份（美国站 {@code vsmall.2c}）。
     *
     * @param bizCode 单据上的业务身份编码，没有传 {@code null} 或空串
     */
    static BizIdentity forExtensions(String bizCode, long sellerId, FulfillmentType fulfillmentType) {
        if (bizCode != null && !bizCode.isBlank()) {
            return BizIdentity.of(bizCode);
        }
        if (sellerId <= 0) {
            return BizIdentity.of(BizIdentityRules.siteAndMode());
        }
        return BizIdentityRules.candidate(sellerId, fulfillmentType, null);
    }

    /** 编码是否已登记（不论状态）。 */
    boolean exists(String code);

    /** 全部业务身份，按编码的层级（根在前）与编码排序。 */
    List<BizIdentityView> list();

    /**
     * 新增业务身份（管理后台「扩展与接入」，平台 SPI 计划 R6，变更 platform-spi #276；调用方与审计在同一事务）。父身份由编码推出
     * （去掉最左一段），须已登记且启用；只有一段的编码是新的根（如预留的 {@code 2b}）。新增即启用，提交后本实例立即生效、其他实例最迟 30 秒。
     *
     * @throws com.yuanyuan.common.BizException CONFIG_BIZ_IDENTITY_INVALID（编码、名称）、CONFIG_BIZ_IDENTITY_EXISTS、
     *     CONFIG_BIZ_IDENTITY_ILLEGAL_STATE（父身份未登记或已停用）
     */
    BizIdentityView create(CreateCommand cmd);

    /**
     * 停用或重新启用（条件更新 WHERE version）。停用后该身份不能再产生新订单（{@link #resolve} 拒绝，不越级回落），存量单据照常走完；
     * 还有启用中的子身份时不能停用（先停子身份），父身份停用时不能启用。
     *
     * @throws com.yuanyuan.common.BizException CONFIG_BIZ_IDENTITY_NOT_FOUND、CONFIG_BIZ_IDENTITY_ILLEGAL_STATE、CONFIG_VERSION_CONFLICT
     */
    StatusChange setStatus(SetStatusCommand cmd);

    /** @param name 后台显示名，1–128 字 */
    record CreateCommand(String code, String name, long operatorId) {}

    /** @param active true 启用、false 停用 @param expectedVersion 列表返回的版本 */
    record SetStatusCommand(String code, boolean active, int expectedVersion, long operatorId) {}

    /** 供调用方写审计：状态没变时 {@code oldStatus} 与 {@code newStatus} 相同、版本不变。 */
    record StatusChange(String code, String oldStatus, String newStatus, int version) {}
}
