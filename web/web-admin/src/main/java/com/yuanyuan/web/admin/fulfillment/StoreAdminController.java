package com.yuanyuan.web.admin.fulfillment;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.merchant.api.MerchantApi.SaveStoreCommand;
import com.yuanyuan.merchant.api.MerchantApi.StoreView;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台“门店管理”（服务券适用门店；迭代 5 切片 5A，变更 iteration-5 #9）：列表、新建、修改（version）、启用 / 停用（status）。
 * 权限 merchant:store；门店列表的读接口也对核销员（fulfillment:voucher:redeem）与商品编辑（product:offer，选择适用门店）开放。写操作与审计同一事务。
 */
@Tag(name = "admin-store")
@RestController
@RequestMapping("/api/admin/v1/merchant/stores")
class StoreAdminController {

    private static final long SELLER = MerchantApi.SELF_SELLER_ID;

    private final MerchantApi merchants;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    StoreAdminController(MerchantApi merchants, AuditApi audit, TransactionTemplate tx) {
        this.merchants = merchants;
        this.audit = audit;
        this.tx = tx;
    }

    record StoreItem(
            String id,
            String name,
            String address,
            String city,
            String state,
            String zip,
            String timezone,
            String status,
            int version) {
        static StoreItem of(StoreView s) {
            return new StoreItem(
                    String.valueOf(s.id()),
                    s.name(),
                    s.address(),
                    s.city(),
                    s.state(),
                    s.zip(),
                    s.timezone(),
                    s.status(),
                    s.version());
        }
    }

    record StoreSaveRequest(
            String name,
            String address,
            String city,
            String state,
            String zip,
            String timezone,
            String status,
            Integer version) {}

    @Operation(summary = "门店列表（含停用）")
    @RequirePermission({Permissions.MERCHANT_STORE, Permissions.FULFILLMENT_VOUCHER_REDEEM, Permissions.PRODUCT_OFFER})
    @GetMapping
    List<StoreItem> list() {
        return merchants.listStores(SELLER, false).stream().map(StoreItem::of).toList();
    }

    @Operation(summary = "新建门店")
    @RequirePermission(Permissions.MERCHANT_STORE)
    @PostMapping
    StoreItem create(@RequestBody StoreSaveRequest req, HttpServletRequest http) {
        return save(null, req, http);
    }

    @Operation(summary = "修改门店（version 乐观锁；status ACTIVE / DISABLED）")
    @RequirePermission(Permissions.MERCHANT_STORE)
    @PutMapping("/{id}")
    StoreItem update(@PathVariable String id, @RequestBody StoreSaveRequest req, HttpServletRequest http) {
        return save(VoucherDeskAdminController.id(id, "id"), req, http);
    }

    private StoreItem save(Long id, StoreSaveRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        return tx.execute(s -> {
            StoreView v = merchants.saveStore(new SaveStoreCommand(
                    id,
                    SELLER,
                    req.name(),
                    req.address(),
                    req.city(),
                    req.state(),
                    req.zip(),
                    req.timezone(),
                    req.status(),
                    req.version()));
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    operator,
                    SELLER,
                    "merchant:store:save",
                    "STORE",
                    String.valueOf(v.id()),
                    Map.of("name", v.name(), "status", v.status()),
                    null,
                    http.getRemoteAddr()));
            return StoreItem.of(v);
        });
    }
}
