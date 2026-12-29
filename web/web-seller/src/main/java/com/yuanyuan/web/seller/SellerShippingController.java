package com.yuanyuan.web.seller;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FreightRuleDto;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FreightTemplateDto;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShipFromDto;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.inventory.api.WarehouseAdminApi.AddressDto;
import com.yuanyuan.inventory.api.WarehouseAdminApi.SaveWarehouseCommand;
import com.yuanyuan.inventory.api.WarehouseAdminApi.WarehouseView;
import com.yuanyuan.merchant.api.MerchantError;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffSession;
import com.yuanyuan.merchant.api.SellerPermissions;
import com.yuanyuan.user.api.GeoRegionApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 发货设置（变更 iteration-5 #1066）：一个商家一个发货仓、一份运费。发货仓要先建好才能建商品：库存行建在默认仓上。退货也寄回这个地址。
 */
@Tag(name = "seller-shipping")
@RestController
@RequestMapping("/api/seller/v1/shipping")
class SellerShippingController {

    private static final String STANDARD = "STANDARD";
    private static final String WAREHOUSE_TYPE = "SELLER_SITE";
    private static final String OPERATOR = "SELLER";
    private static final int PRIORITY = 100;

    private final WarehouseAdminApi warehouses;
    private final SellerFulfillmentApi fulfillment;
    private final GeoRegionApi geo;
    private final SellerAudit audit;
    private final TransactionTemplate tx;

    SellerShippingController(
            WarehouseAdminApi warehouses,
            SellerFulfillmentApi fulfillment,
            GeoRegionApi geo,
            SellerAudit audit,
            TransactionTemplate tx) {
        this.warehouses = warehouses;
        this.fulfillment = fulfillment;
        this.geo = geo;
        this.audit = audit;
        this.tx = tx;
    }

    /**
     * 发货仓；美国站填 state（两位字母）与 postalCode，中国站填省市区、6 位区划码与手机号。
     *
     * @param regionCode 中国站必填的末级区划代码，省市区名称由它回填；美国站填城市与州
     * @param version 首次保存为空
     */
    record SellerShipFromJson(
            String contactName,
            String phone,
            String line1,
            String line2,
            String city,
            String district,
            String state,
            String regionCode,
            String postalCode,
            LocalTime cutoffTime,
            Integer handlingDays,
            Integer version) {
        @Override
        public String toString() {
            return "SellerShipFromJson[state=" + state + "]";
        }
    }

    /** @param regionCodes 美国州两位字母，中国省级区划码前两位 */
    record SellerFreightRegionJson(
            List<String> regionCodes, boolean undeliverable, SellerMoneyJson firstFee, SellerMoneyJson additionalFee) {}

    /**
     * @param chargeMode FIXED（每单固定）/ BY_QUANTITY（首件 + 每多一件）
     * @param regions 与默认不同的地区
     */
    record SellerFreightJson(
            String chargeMode,
            SellerMoneyJson firstFee,
            SellerMoneyJson additionalFee,
            List<SellerFreightRegionJson> regions,
            Integer version) {}

    /** 两项都不为空才能建商品、上架。 */
    record SellerShippingJson(SellerShipFromJson shipFrom, SellerFreightJson freight) {}

    @Operation(operationId = "sellerShipping", summary = "发货仓与运费设置；没设置过的为空")
    @GetMapping
    @RequirePermission({SellerPermissions.ORDER_SHIP, SellerPermissions.PRODUCT})
    SellerShippingJson get(HttpServletRequest http) {
        return view(SellerSessions.current(http).sellerId());
    }

    @Operation(operationId = "sellerShipFromSave", summary = "保存发货仓地址、截单时间与备货天数")
    @PutMapping("/ship-from")
    @RequirePermission(SellerPermissions.ORDER_SHIP)
    SellerShippingJson saveShipFrom(@RequestBody SellerShipFromJson req, HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        if (req.handlingDays() == null) {
            throw SellerArguments.invalid();
        }
        Area area = area(req);
        return tx.execute(st -> {
            WarehouseView w = warehouse(warehouses, me.sellerId());
            SaveWarehouseCommand cmd = new SaveWarehouseCommand(
                    me.sellerId(),
                    "S" + me.sellerId(),
                    me.sellerName(),
                    WAREHOUSE_TYPE,
                    OPERATOR,
                    new AddressDto(
                            req.line1(),
                            req.line2(),
                            area.city(),
                            area.state(),
                            req.postalCode(),
                            SiteContext.country(),
                            area.district(),
                            req.regionCode()),
                    SiteContext.businessZone().getId(),
                    req.cutoffTime(),
                    req.handlingDays(),
                    Set.of(),
                    PRIORITY,
                    true,
                    me.staffId());
            long id;
            if (w == null) {
                id = warehouses.createWarehouse(cmd);
            } else {
                if (req.version() == null) {
                    throw SellerArguments.invalid();
                }
                id = w.id();
                warehouses.updateWarehouse(id, cmd, req.version());
            }
            fulfillment.saveShipFrom(
                    me.sellerId(),
                    new ShipFromDto(
                            id,
                            req.contactName(),
                            me.sellerName(),
                            req.line1(),
                            req.line2(),
                            area.city(),
                            area.district(),
                            area.state(),
                            req.postalCode(),
                            SiteContext.country(),
                            req.regionCode(),
                            req.phone()),
                    me.staffId());
            audit.record(http, "merchant:shipping:ship-from", "WAREHOUSE", String.valueOf(id), Map.of());
            return view(me.sellerId());
        });
    }

    private record Area(String state, String city, String district) {}

    /** 中国站只认区划代码，省市区名称按区划表回填；美国站原样用填的城市与州。 */
    private Area area(SellerShipFromJson req) {
        if (!SiteContext.chinaSite()) {
            return new Area(req.state(), req.city(), null);
        }
        String code = req.regionCode() == null ? "" : req.regionCode().strip();
        GeoRegionApi.RegionPath p = code.matches("\\d{6}") ? geo.path(code).orElse(null) : null;
        if (p == null || !p.leaf() || !p.enabled()) {
            throw SellerArguments.invalid();
        }
        // 不设区的地级市没有区县名，用城市名补上：快递接口要求区县非空
        return new Area(
                p.province(), p.city(), p.district() == null || p.district().isBlank() ? p.city() : p.district());
    }

    @Operation(operationId = "sellerFreightSave", summary = "保存运费；只影响之后的订单")
    @PutMapping("/freight")
    @RequirePermission(SellerPermissions.ORDER_SHIP)
    SellerShippingJson saveFreight(@RequestBody SellerFreightJson req, HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        if (!"FIXED".equals(req.chargeMode()) && !"BY_QUANTITY".equals(req.chargeMode())) {
            throw SellerArguments.invalid();
        }
        List<FreightRuleDto> rules = new ArrayList<>();
        List<SellerFreightRegionJson> regions = req.regions() == null ? List.of() : req.regions();
        String regionType = SiteContext.chinaSite() ? "PROVINCE" : "STATE";
        for (SellerFreightRegionJson r : regions) {
            rules.add(rule(
                    req,
                    regionType,
                    r.regionCodes(),
                    r.undeliverable(),
                    r.firstFee(),
                    r.additionalFee(),
                    rules.size()));
        }
        rules.add(rule(req, "ALL", List.of(), false, req.firstFee(), req.additionalFee(), rules.size()));
        return tx.execute(st -> {
            FreightTemplateDto old = freight(me.sellerId());
            long id = fulfillment.saveFreightTemplate(new FreightTemplateDto(
                    old == null ? null : old.id(),
                    me.sellerId(),
                    "S" + me.sellerId(),
                    req.chargeMode(),
                    true,
                    rules,
                    null,
                    old == null ? null : req.version(),
                    me.staffId(),
                    DeliveryBy.SELLER));
            audit.record(http, "merchant:shipping:freight", "FREIGHT_TEMPLATE", String.valueOf(id), Map.of());
            return view(me.sellerId());
        });
    }

    private static FreightRuleDto rule(
            SellerFreightJson req,
            String regionType,
            List<String> codes,
            boolean undeliverable,
            SellerMoneyJson first,
            SellerMoneyJson additional,
            int priority) {
        if (!undeliverable && SellerMoneyJson.toMoney(first) == null) {
            throw SellerArguments.invalid();
        }
        boolean perItem = "BY_QUANTITY".equals(req.chargeMode());
        return new FreightRuleDto(
                STANDARD,
                regionType,
                codes,
                undeliverable,
                BigDecimal.ONE,
                undeliverable ? null : SellerMoneyJson.toMoney(first),
                BigDecimal.ONE,
                undeliverable || !perItem ? null : SellerMoneyJson.toMoney(additional),
                priority);
    }

    /** 商家自己的发货仓；没设置过为空。 */
    static WarehouseView warehouse(WarehouseAdminApi warehouses, long sellerId) {
        return warehouses.listWarehouses(sellerId).stream()
                .filter(w -> w.isDefault() && "ACTIVE".equals(w.status()))
                .findFirst()
                .orElse(null);
    }

    static WarehouseView requireWarehouse(WarehouseAdminApi warehouses, long sellerId) {
        WarehouseView w = warehouse(warehouses, sellerId);
        if (w == null) {
            throw new BizException(MerchantError.MERCHANT_SHIPPING_REQUIRED);
        }
        return w;
    }

    private FreightTemplateDto freight(long sellerId) {
        return fulfillment.listFreightTemplates(sellerId).stream()
                .filter(t -> t.isDefault() && t.deliveryBy() == DeliveryBy.SELLER)
                .findFirst()
                .orElse(null);
    }

    private SellerShippingJson view(long sellerId) {
        WarehouseView w = warehouse(warehouses, sellerId);
        return new SellerShippingJson(
                w == null
                        ? null
                        : shipFrom(w, fulfillment.getShipFrom(sellerId, w.id()).orElse(null)),
                freightJson(freight(sellerId)));
    }

    private static SellerShipFromJson shipFrom(WarehouseView w, ShipFromDto f) {
        AddressDto a = w.address();
        return new SellerShipFromJson(
                f == null ? null : f.name(),
                f == null ? null : f.phone(),
                a.line1(),
                a.line2(),
                a.city(),
                a.district(),
                a.state(),
                a.regionCode(),
                a.postalCode(),
                w.cutoffTime(),
                w.handlingDays(),
                w.version());
    }

    private static SellerFreightJson freightJson(FreightTemplateDto t) {
        if (t == null) {
            return null;
        }
        FreightRuleDto all = t.rules().stream()
                .filter(r -> "ALL".equals(r.regionType()))
                .findFirst()
                .orElseThrow();
        return new SellerFreightJson(
                t.chargeMode(),
                SellerMoneyJson.of(all.firstFee()),
                SellerMoneyJson.of(all.additionalFee()),
                t.rules().stream()
                        .filter(r -> !"ALL".equals(r.regionType()))
                        .map(r -> new SellerFreightRegionJson(
                                r.regionCodes(),
                                r.undeliverable(),
                                SellerMoneyJson.of(r.firstFee()),
                                SellerMoneyJson.of(r.additionalFee())))
                        .toList(),
                t.version());
    }
}
