package com.yuanyuan.web.admin.merchant;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.SellerOnboardingApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 订单、售后列表的商家名称与筛选项（变更 iteration-5 #1067）：只有 id 与名称，看订单或处理售后的员工都能读。 */
@Tag(name = "merchant-sellers")
@RestController
class SellerOptionController {

    /** 下拉一次取完；商家更多时改为搜索。 */
    private static final int LIMIT = 100;

    private final SellerOnboardingApi onboarding;

    SellerOptionController(SellerOnboardingApi onboarding) {
        this.onboarding = onboarding;
    }

    record SellerOption(String sellerId, String name) {}

    @Operation(operationId = "merchantSellerOptions", summary = "第三方商家的 id 与名称（不含自营）；没有商家时为空")
    @GetMapping("/api/admin/v1/merchant/seller-options")
    @RequirePermission({Permissions.TRADE_ORDER_READ, Permissions.AFTERSALE_HANDLE, Permissions.AFTERSALE_INSPECT})
    List<SellerOption> options() {
        return onboarding
                .sellers(new SellerOnboardingApi.SellerFilter(null, null, false), new PageQuery(1, LIMIT))
                .items()
                .stream()
                .map(s -> new SellerOption(String.valueOf(s.sellerId()), s.name()))
                .toList();
    }
}
