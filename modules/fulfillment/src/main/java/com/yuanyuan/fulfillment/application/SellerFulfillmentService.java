package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.fulfillment.domain.FreightCalculator;
import com.yuanyuan.fulfillment.infrastructure.FreightTemplateMapper;
import com.yuanyuan.fulfillment.infrastructure.FreightTemplateRow;
import com.yuanyuan.fulfillment.infrastructure.FreightTemplateRuleMapper;
import com.yuanyuan.fulfillment.infrastructure.FreightTemplateRuleRow;
import com.yuanyuan.fulfillment.infrastructure.ShipFromAddressRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 运费模板维护（管理后台“物流与发货设置 / 运费模板”）。每个卖家、每个配送方至多一个默认模板，第一个模板自动为默认；
 * 默认模板不能直接取消默认或停用（先把另一个模板设为默认）。规则整体替换；每个用到的服务级别必须有一条 ALL 兜底规则。
 */
@Service
class SellerFulfillmentService implements SellerFulfillmentApi {

    static final Set<String> SERVICE_LEVELS = Set.of("STANDARD", "EXPEDITED");
    static final BigDecimal MAX_FEE = new BigDecimal("9999.99");

    private final FreightTemplateMapper templates;
    private final FreightTemplateRuleMapper rules;
    private final FreightTemplates reader;
    private final IdGenerator ids;
    private final Clock clock;

    SellerFulfillmentService(
            FreightTemplateMapper templates,
            FreightTemplateRuleMapper rules,
            FreightTemplates reader,
            IdGenerator ids,
            Clock clock,
            FulfillmentStore store,
            DeliveryQueries queries,
            LabelService labels,
            VoidService voids,
            ShipmentProgress progress,
            WarehouseOps warehouseOps,
            DelayService delays,
            DeliveryControl control,
            SellerShipService sellerShip,
            VoucherService vouchers,
            CredentialService credentials,
            VirtualLifecycle virtualLifecycle) {
        this.templates = templates;
        this.rules = rules;
        this.reader = reader;
        this.ids = ids;
        this.clock = clock;
        this.store = store;
        this.queries = queries;
        this.labels = labels;
        this.voids = voids;
        this.progress = progress;
        this.warehouseOps = warehouseOps;
        this.delays = delays;
        this.control = control;
        this.sellerShip = sellerShip;
        this.vouchers = vouchers;
        this.credentials = credentials;
        this.virtualLifecycle = virtualLifecycle;
    }

    private final VoucherService vouchers;
    private final CredentialService credentials;
    private final VirtualLifecycle virtualLifecycle;

    // ---------------- 迭代 5 切片 5A：核销台与凭证池 ----------------

    @Override
    @Transactional(readOnly = true)
    public VoucherLookupView lookupVoucher(LookupVoucherQuery query) {
        return vouchers.lookup(query);
    }

    @Override
    public BuyerFulfillmentApi.RedemptionView redeem(RedeemCommand cmd) {
        return vouchers.redeem(cmd);
    }

    @Override
    public void reverseRedemption(long sellerId, String redemptionNo, long operatorId) {
        vouchers.reverse(sellerId, redemptionNo, operatorId);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<RedemptionRowView> listRedemptions(RedemptionQuery query) {
        return vouchers.list(query);
    }

    @Override
    public ImportResult importCredentials(ImportCredentialsCommand cmd) {
        return credentials.importCredentials(cmd);
    }

    @Override
    @Transactional(readOnly = true)
    public List<CredentialPoolView> listCredentialPools(long sellerId) {
        return credentials.pools(sellerId);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<CredentialPoolItemView> listCredentialPoolItems(
            long sellerId, long offerId, String status, com.yuanyuan.common.PageQuery page) {
        return credentials.items(sellerId, offerId, status, page);
    }

    @Override
    public void voidCredential(long sellerId, long poolId, long operatorId) {
        credentials.voidCredential(sellerId, poolId, operatorId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<VirtualFailureView> listVirtualFailures(long sellerId) {
        return virtualLifecycle.failures(sellerId);
    }

    @Override
    public void retryVirtualFulfillment(long sellerId, String orderNo, long operatorId) {
        virtualLifecycle.retryManually(sellerId, orderNo);
    }

    private final FulfillmentStore store;
    private final DeliveryQueries queries;
    private final LabelService labels;
    private final VoidService voids;
    private final ShipmentProgress progress;
    private final WarehouseOps warehouseOps;
    private final DelayService delays;
    private final DeliveryControl control;
    private final SellerShipService sellerShip;

    // ---------------- 迭代 3：发货中心与发货设置（切片 1） ----------------

    @Override
    @Transactional(readOnly = true)
    public com.yuanyuan.common.PageResult<DeliveryOrderRowView> listDeliveryOrders(DeliveryOrderQuery query) {
        return queries.list(query);
    }

    @Override
    @Transactional(readOnly = true)
    public com.yuanyuan.common.PageResult<DeliveryOrderRowView> listRiskHolds(
            String keyword, com.yuanyuan.common.PageQuery page) {
        return queries.listRiskHolds(keyword, page);
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Map<String, java.time.Instant> shipDeadlines(
            long sellerId, java.util.Collection<String> orderNos) {
        return queries.shipDeadlines(sellerId, orderNos);
    }

    /** 人工批量打单：逐单独立处理（外部调用不包在事务里），一单失败不影响其他单。 */
    @Override
    public BatchLabelResult batchCreateLabels(BatchLabelCommand cmd) {
        if (cmd == null
                || cmd.deliveryNos() == null
                || cmd.deliveryNos().isEmpty()
                || cmd.deliveryNos().size() > 100) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.select1To100Shipments"));
        }
        List<LabelOutcome> outcomes = new ArrayList<>();
        for (String no : cmd.deliveryNos()) {
            store.ownedDelivery(cmd.sellerId(), no);
            outcomes.add(labels.label(no, cmd.overrides() == null ? List.of() : cmd.overrides(), true));
        }
        return new BatchLabelResult(outcomes);
    }

    @Override
    public String mergeLabelsPdf(long sellerId, List<String> packageNos, PrintContent content) {
        return warehouseOps.mergeLabels(sellerId, packageNos, content, 0L);
    }

    @Override
    public byte[] downloadLabelBatch(long sellerId, String batchNo) {
        return warehouseOps.labelBatch(sellerId, batchNo);
    }

    /** 人工作废面单（出库前、未挂交接批次）：发货单回到待打单并进入人工队列（不自动重打）。 */
    @Override
    @Transactional
    public void voidLabel(long sellerId, String packageNo, long operatorId) {
        com.yuanyuan.fulfillment.infrastructure.PackageRow p = store.pkgForUpdate(packageNo);
        if (p == null || p.sellerId != sellerId) {
            throw new BizException(FulfillmentError.FUL_PACKAGE_NOT_FOUND);
        }
        if (!PackageStatus.LABELED.name().equals(p.status)) {
            throw new BizException(FulfillmentError.FUL_STATE_INVALID);
        }
        voids.request(p);
        if (FulfillmentStore.outbound(p)) {
            store.deliveries.update(
                    null,
                    new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<
                                    com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow>()
                            .set("status", DeliveryStatus.PENDING_LABEL.name())
                            .set("auto_label_at", null)
                            .set("updated_at", store.nowLdt())
                            .setSql("version = version + 1")
                            .eq("delivery_no", p.bizNo)
                            .eq("status", DeliveryStatus.LABELED.name()));
        }
    }

    @Override
    public OutboundResult confirmOutbound(ScanOutboundCommand cmd) {
        return progress.confirmOutbound(cmd);
    }

    @Override
    public SellerFulfillmentApi.ReturnReceiveResult receiveReturnToSender(ScanOutboundCommand cmd) {
        return progress.receiveReturnToSender(cmd);
    }

    @Override
    public ShipResult shipBySeller(ShipCommand cmd) {
        return sellerShip.ship(cmd);
    }

    @Override
    public BatchShipResult importTracking(ImportTrackingCommand cmd) {
        return sellerShip.importTracking(cmd);
    }

    @Override
    public void updateTrackingNo(UpdateTrackingCommand cmd) {
        sellerShip.updateTrackingNo(cmd);
    }

    @Override
    @Transactional(readOnly = true)
    public List<CarrierOptionView> listSellerCarriers() {
        return sellerShip.carriers();
    }

    @Override
    public HandoverView createHandover(CreateHandoverCommand cmd) {
        return warehouseOps.createHandover(cmd);
    }

    @Override
    @Transactional(readOnly = true)
    public List<HandoverView> listHandovers(long sellerId, Long warehouseId, java.time.LocalDate date) {
        return warehouseOps.listHandovers(sellerId, warehouseId, date);
    }

    @Override
    public void registerNewShipBy(RegisterShipByCommand cmd) {
        delays.register(cmd);
    }

    @Override
    @Transactional(readOnly = true)
    public List<com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.DelayNoticeView> listDelayNotices(
            long sellerId, String orderNo) {
        return delays.list(orderNo, null).stream()
                .filter(n -> store.delivery(n.deliveryNo()).sellerId == sellerId)
                .toList();
    }

    @Override
    public void releaseRiskHold(String deliveryNo, long operatorId) {
        control.releaseRiskHold(deliveryNo);
    }

    @Override
    public void saveShippingRules(long sellerId, List<ShippingRuleDto> rules, int expectedVersion, long operatorId) {
        queries.saveRules(sellerId, rules, expectedVersion);
    }

    @Override
    @Transactional(readOnly = true)
    public ShippingRulesView listShippingRules(long sellerId) {
        return queries.rules(sellerId);
    }

    @Override
    public void savePackagingPresets(long sellerId, List<PackagingPresetDto> presets, long operatorId) {
        queries.savePresets(sellerId, presets);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PackagingPresetDto> listPackagingPresets(long sellerId) {
        return queries.presets(sellerId);
    }

    @Override
    public void saveSetting(FulfillmentSettingDto setting) {
        queries.saveSetting(setting);
    }

    @Override
    @Transactional(readOnly = true)
    public FulfillmentSettingDto getSetting(long sellerId) {
        return queries.setting(sellerId);
    }

    @Override
    public List<LogisticsProviderView> listLogisticsProviders() {
        return store.logisticsProviders();
    }

    @Override
    public void requireSelectableProvider(String code) {
        if (store.logisticsProviders().stream()
                .noneMatch(p -> p.selectable() && p.code().equals(code))) {
            throw new BizException(FulfillmentError.FUL_LOGISTICS_PROVIDER_UNAVAILABLE);
        }
    }

    // ---------------- 中国站 C4-2d2：发货地址 ----------------

    @Override
    @Transactional(readOnly = true)
    public Optional<ShipFromDto> getShipFrom(long sellerId, long warehouseId) {
        ownWarehouse(sellerId, warehouseId);
        ShipFromAddressRow r =
                store.shipFrom.selectOne(new QueryWrapper<ShipFromAddressRow>().eq("warehouse_id", warehouseId));
        return Optional.ofNullable(r)
                .map(x -> new ShipFromDto(
                        x.warehouseId,
                        x.name,
                        x.company,
                        x.street1,
                        x.street2,
                        x.city,
                        x.district,
                        x.state,
                        x.zip,
                        x.country,
                        x.regionCode,
                        x.phone));
    }

    @Override
    @Transactional
    public void saveShipFrom(long sellerId, ShipFromDto a, long operatorId) {
        ownWarehouse(sellerId, a.warehouseId());
        String country =
                blank(a.country()) ? SiteContext.country() : a.country().strip();
        boolean china = "CN".equals(country);
        if (blank(a.name()) || blank(a.street1()) || blank(a.city()) || blank(a.state()) || blank(a.phone())) {
            throw shipFromInvalid("required");
        }
        if (china) {
            if (blank(a.district())
                    || blank(a.regionCode())
                    || !a.regionCode().strip().matches("\\d{6}")) {
                throw shipFromInvalid("chinaRegion");
            }
            if (!a.phone().strip().matches("1\\d{10}")) {
                throw shipFromInvalid("chinaPhone");
            }
        } else if (!a.state().strip().matches("[A-Z]{2}") || blank(a.zip())) {
            throw shipFromInvalid("usState");
        }
        ShipFromAddressRow row =
                store.shipFrom.selectOne(new QueryWrapper<ShipFromAddressRow>().eq("warehouse_id", a.warehouseId()));
        boolean insert = row == null;
        if (insert) {
            row = new ShipFromAddressRow();
            row.id = ids.nextId();
            row.warehouseId = a.warehouseId();
        }
        row.name = a.name().strip();
        row.company = trimToNull(a.company());
        row.street1 = a.street1().strip();
        row.street2 = trimToNull(a.street2());
        row.city = a.city().strip();
        row.district = china ? a.district().strip() : null;
        row.state = a.state().strip();
        // 中国地址邮编选填（快递鸟不要求），列不可空时存空串
        row.zip = blank(a.zip()) ? "" : a.zip().strip();
        row.country = country;
        row.regionCode = china ? a.regionCode().strip() : null;
        row.phone = a.phone().strip();
        row.updatedAt = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        if (insert) {
            store.shipFrom.insert(row);
        } else {
            store.shipFrom.updateById(row);
        }
    }

    private void ownWarehouse(long sellerId, long warehouseId) {
        boolean owned = store.warehouses.listWarehouses(sellerId).stream().anyMatch(w -> w.id() == warehouseId);
        if (!owned) {
            throw shipFromInvalid("warehouse");
        }
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    private static String trimToNull(String v) {
        return blank(v) ? null : v.strip();
    }

    private static BizException shipFromInvalid(String variant) {
        return new BizException(
                FulfillmentError.FUL_SHIP_FROM_INVALID,
                MessageText.variant(FulfillmentError.FUL_SHIP_FROM_INVALID, variant));
    }

    // ---------------- 迭代 2：运费模板 ----------------

    /**
     * 新建或修改运费模板（含全部规则，修改时整组替换）：新建时卖家该配送方还没有缺省模板的自动设为缺省；修改要求模板启用中并带 version
     * （条件更新，冲突报 FUL_FREIGHT_TEMPLATE_CONFLICT），缺省模板不能直接取消缺省或改配送方，须先把另一个设为缺省。
     * 设为缺省时清掉同卖家同配送方的其他缺省。返回模板 id。
     */
    @Override
    @Transactional
    public long saveFreightTemplate(FreightTemplateDto t) {
        DeliveryBy deliveryBy = DeliveryBy.orPlatform(t.deliveryBy());
        validate(t, deliveryBy);
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        long operator = t.operatorId() == null ? 0L : t.operatorId();
        FreightTemplateRow row = new FreightTemplateRow();
        row.sellerId = t.sellerId();
        row.deliveryBy = deliveryBy;
        row.name = t.name().trim();
        row.chargeMode = t.chargeMode();
        row.operatorId = operator;
        row.updatedAt = now;
        boolean makeDefault;
        if (t.id() == null) {
            makeDefault = t.isDefault() || templates.findDefault(t.sellerId(), deliveryBy) == null;
            row.id = ids.nextId();
            row.isDefault = makeDefault;
            row.status = "ACTIVE";
            row.version = 0;
            row.createdAt = now;
            templates.insert(row);
        } else {
            FreightTemplateRow current = owned(t.sellerId(), t.id());
            if (!"ACTIVE".equals(current.status)) {
                throw new BizException(
                        FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID,
                        MessageText.variant(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "theTemplateIsDisabled"));
            }
            if (t.version() == null) {
                throw new BizException(
                        FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID,
                        MessageText.variant(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "versionIsRequired"));
            }
            boolean wasDefault = Boolean.TRUE.equals(current.isDefault);
            if (wasDefault && (!t.isDefault() || !Objects.equals(current.deliveryBy, deliveryBy))) {
                throw new BizException(
                        FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID,
                        MessageText.variant(
                                FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "setAnotherDefaultTemplateFirst"));
            }
            makeDefault = t.isDefault();
            row.id = t.id();
            row.isDefault = makeDefault;
            if (templates.updateGuarded(row, t.version()) == 0) {
                throw new BizException(FulfillmentError.FUL_FREIGHT_TEMPLATE_CONFLICT);
            }
            templates.deleteRules(row.id);
        }
        if (makeDefault) {
            templates.clearOtherDefaults(t.sellerId(), deliveryBy, row.id, now);
        }
        for (FreightRuleDto r : t.rules()) {
            FreightTemplateRuleRow rr = new FreightTemplateRuleRow();
            rr.id = ids.nextId();
            rr.templateId = row.id;
            rr.serviceLevel = r.serviceLevel();
            rr.regionType = r.regionType();
            rr.regionCodes = "STATE".equals(r.regionType()) || "PROVINCE".equals(r.regionType())
                    ? FreightTemplates.JSON.writeValueAsString(upper(r.regionCodes()))
                    : null;
            rr.undeliverable = r.undeliverable();
            rr.firstUnit = r.firstUnit();
            rr.firstFee = amount(r.firstFee());
            rr.additionalUnit = r.additionalUnit() == null ? BigDecimal.ZERO : r.additionalUnit();
            rr.additionalFee = amount(r.additionalFee());
            rr.currency = SiteContext.currencyCode();
            rr.priority = r.priority();
            rules.insert(rr);
        }
        return row.id;
    }

    @Override
    @Transactional(readOnly = true)
    public List<FreightTemplateDto> listFreightTemplates(long sellerId) {
        List<FreightTemplateRow> rows = templates.selectList(
                new QueryWrapper<FreightTemplateRow>().eq("seller_id", sellerId).orderByAsc("delivery_by", "id"));
        List<FreightTemplateDto> result = new ArrayList<>();
        for (FreightTemplateRow r : rows) {
            List<FreightRuleDto> ruleDtos = reader.rulesOf(r.id).stream()
                    .map(x -> new FreightRuleDto(
                            x.serviceLevel,
                            x.regionType,
                            FreightTemplates.codes(x.regionCodes),
                            Boolean.TRUE.equals(x.undeliverable),
                            x.firstUnit,
                            Money.of(x.firstFee, SiteContext.currency()),
                            x.additionalUnit,
                            Money.of(x.additionalFee, SiteContext.currency()),
                            x.priority == null ? 0 : x.priority))
                    .toList();
            result.add(new FreightTemplateDto(
                    r.id,
                    r.sellerId,
                    r.name,
                    r.chargeMode,
                    Boolean.TRUE.equals(r.isDefault),
                    ruleDtos,
                    r.status,
                    r.version,
                    r.operatorId,
                    r.deliveryBy));
        }
        return result;
    }

    @Override
    @Transactional
    public void disableFreightTemplate(long sellerId, long templateId, long operatorId) {
        FreightTemplateRow t = owned(sellerId, templateId);
        if ("DISABLED".equals(t.status)) {
            return; // 幂等
        }
        if (Boolean.TRUE.equals(t.isDefault)) {
            throw new BizException(
                    FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID,
                    MessageText.variant(
                            FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "setAnotherDefaultTemplateBefore"));
        }
        if (templates.disable(
                        templateId, t.version, operatorId, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                == 0) {
            throw new BizException(FulfillmentError.FUL_FREIGHT_TEMPLATE_CONFLICT);
        }
    }

    private FreightTemplateRow owned(long sellerId, long id) {
        FreightTemplateRow t = templates.selectById(id);
        if (t == null || t.sellerId != sellerId) {
            throw new BizException(FulfillmentError.FUL_FREIGHT_TEMPLATE_NOT_FOUND);
        }
        return t;
    }

    /**
     * 校验运费模板：名称、计费方式、至少一条规则；每条规则的服务等级、地区类型（ALL、美国州两位字母、中国省级区划码前两位），
     * 可配送的规则首重（件）为正（固定运费可为 0）、费用非负且不超过上限、有续费时须有续重单位；每个服务等级恰好一条 ALL 规则兜底。
     */
    static void validate(FreightTemplateDto t, DeliveryBy deliveryBy) {
        if (t.name() == null || t.name().isBlank() || t.name().trim().length() > 64) {
            throw invalid(MessageText.variant(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "nameRequired"));
        }
        FreightCalculator.ChargeMode mode = null;
        try {
            mode = FreightCalculator.ChargeMode.valueOf(Objects.requireNonNull(t.chargeMode()));
        } catch (IllegalArgumentException | NullPointerException e) {
            throw invalid(MessageText.variant(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "chargeMode"));
        }
        if (t.rules() == null || t.rules().isEmpty()) {
            throw invalid(MessageText.variant(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "ruleRequired"));
        }
        Map<String, Integer> allRules = new HashMap<>();
        for (FreightRuleDto r : t.rules()) {
            if (r.serviceLevel() == null || !SERVICE_LEVELS.contains(r.serviceLevel())) {
                throw invalid(MessageText.variant(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "serviceLevel"));
            }
            if ("ALL".equals(r.regionType())) {
                allRules.merge(r.serviceLevel(), 1, Integer::sum);
            } else if ("STATE".equals(r.regionType())) {
                if (r.regionCodes() == null
                        || r.regionCodes().isEmpty()
                        || r.regionCodes().stream()
                                .anyMatch(c -> c == null
                                        || !c.trim().toUpperCase(Locale.ROOT).matches("[A-Z]{2}"))) {
                    throw invalid(MessageText.variant(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "stateCodes"));
                }
            } else if ("PROVINCE".equals(r.regionType())) {
                // 中国站（C3-3c，cn-#35）：省级行政区划代码前两位，如 54 西藏、65 新疆
                if (r.regionCodes() == null
                        || r.regionCodes().isEmpty()
                        || r.regionCodes().stream()
                                .anyMatch(c -> c == null || !c.trim().matches("\\d{2}"))) {
                    throw invalid(MessageText.variant(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "provinceCodes"));
                }
            } else {
                throw invalid(MessageText.variant(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "regionType"));
            }
            if (!r.undeliverable()) {
                if (r.firstUnit() == null
                        || r.firstUnit().signum() < 0
                        || (mode != FreightCalculator.ChargeMode.FIXED
                                && r.firstUnit().signum() == 0)) {
                    throw invalid(
                            MessageText.variant(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "firstUnitPositive"));
                }
                BigDecimal first = amount(r.firstFee());
                BigDecimal add = amount(r.additionalFee());
                BigDecimal addUnit = r.additionalUnit() == null ? BigDecimal.ZERO : r.additionalUnit();
                if (first.signum() < 0 || add.signum() < 0 || addUnit.signum() < 0) {
                    throw invalid(MessageText.variant(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "negative"));
                }
                if (first.compareTo(MAX_FEE) > 0 || add.compareTo(MAX_FEE) > 0) {
                    throw invalid(MessageText.variant(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "feeTooLarge"));
                }
                if (add.signum() > 0 && addUnit.signum() == 0) {
                    throw invalid(MessageText.variant(
                            FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "additionalUnitRequired"));
                }
            } else if (r.firstUnit() == null) {
                throw invalid(MessageText.variant(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "firstUnitRequired"));
            }
        }
        for (FreightRuleDto r : t.rules()) {
            if (allRules.getOrDefault(r.serviceLevel(), 0) != 1) {
                throw invalid(MessageText.variant(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "oneAllRule"));
            }
        }
    }

    private static BigDecimal amount(Money m) {
        if (m == null) {
            return BigDecimal.ZERO;
        }
        if (!SiteContext.currency().equals(m.currency())) {
            throw invalid(MessageText.variant(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "usdOnly"));
        }
        return m.amount();
    }

    private static List<String> upper(List<String> codes) {
        return codes.stream()
                .map(c -> c.trim().toUpperCase(Locale.ROOT))
                .distinct()
                .toList();
    }

    /** 调用处写 {@code throw invalid(...)}：异常在调用方抛出（JaCoCo 才能把该行计为已执行）。 */
    private static BizException invalid(MessageText message) {
        return new BizException(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, message);
    }
}
