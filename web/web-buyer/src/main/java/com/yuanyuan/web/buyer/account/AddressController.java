package com.yuanyuan.web.buyer.account;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.user.api.BuyerApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 地址簿（买家端“账号 / 地址”）：保存前先校验，买家可采用标准化建议或保留原输入。 */
@Tag(name = "buyer-address")
@RestController
@RequestMapping("/api/buyer/v1/addresses")
@BuyerOnly
class AddressController {

    private final BuyerApi buyers;

    AddressController(BuyerApi buyers) {
        this.buyers = buyers;
    }

    record AddressDto(
            String receiverName,
            String phone,
            String country,
            String region,
            String city,
            String line1,
            String line2,
            String postalCode,
            String district,
            String regionCode,
            String longitude,
            String latitude) {

        /**
         * 中国站（设计 §5.5，变更 cn-#24）：regionCode 为区县级行政区划代码（取自 {@code GET /geo/regions}），省市区名称由服务端按代码补齐；
         * 美国站 district / regionCode 不填。
         * longitude / latitude：买家标的地图位置（gcj02 十进制字符串，选填、成对，cn-#170），同城即时配送按它算距离；编辑时不传即清除。country 缺省为站点国家。
         */
        BuyerApi.Address toDomain() {
            return new BuyerApi.Address(
                    receiverName,
                    phone,
                    country == null ? SiteContext.country() : country,
                    region,
                    city,
                    line1,
                    line2,
                    postalCode,
                    district,
                    regionCode,
                    decimal(longitude),
                    decimal(latitude));
        }

        static AddressDto of(BuyerApi.Address a) {
            return a == null
                    ? null
                    : new AddressDto(
                            a.receiverName(),
                            a.phone(),
                            a.country(),
                            a.region(),
                            a.city(),
                            a.line1(),
                            a.line2(),
                            a.postalCode(),
                            a.district(),
                            a.regionCode(),
                            a.longitude() == null ? null : a.longitude().toPlainString(),
                            a.latitude() == null ? null : a.latitude().toPlainString());
        }

        /** 不是数字按没选位置处理成越界值，由用户模块统一报 location 字段错误。 */
        private static BigDecimal decimal(String v) {
            if (v == null || v.isBlank()) {
                return null;
            }
            try {
                return new BigDecimal(v.trim());
            } catch (NumberFormatException e) {
                return BigDecimal.ZERO;
            }
        }
    }

    record SaveAddressRequest(AddressDto address, Boolean verified, Boolean isDefault, Integer version) {}

    /** id 为字符串（雪花 id）。 */
    record AddressResponse(
            String id,
            AddressDto address,
            boolean verified,
            boolean isDefault,
            boolean poBox,
            boolean military,
            int version) {}

    record VerifyResponse(
            boolean deliverable,
            boolean skipped,
            AddressDto suggested,
            boolean poBox,
            boolean military,
            Boolean residential,
            List<String> messages) {}

    @Operation(summary = "地址列表（默认地址在前）")
    @GetMapping
    List<AddressResponse> list(HttpServletRequest http) {
        return buyers.listAddresses(Auth.buyer(http).accountId()).stream()
                .map(AddressController::view)
                .toList();
    }

    @Operation(summary = "新增地址（最多 20 个；第一个自动设为默认）")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    AddressResponse create(@RequestBody SaveAddressRequest req, HttpServletRequest http) {
        return view(buyers.saveAddress(
                Auth.buyer(http).accountId(),
                new BuyerApi.SaveAddressCommand(
                        null,
                        domain(req),
                        Boolean.TRUE.equals(req.verified()),
                        Boolean.TRUE.equals(req.isDefault()),
                        null)));
    }

    @Operation(summary = "编辑地址（version 乐观锁）")
    @PutMapping("/{addressId}")
    AddressResponse update(
            @PathVariable String addressId, @RequestBody SaveAddressRequest req, HttpServletRequest http) {
        return view(buyers.saveAddress(
                Auth.buyer(http).accountId(),
                new BuyerApi.SaveAddressCommand(
                        parse(addressId),
                        domain(req),
                        Boolean.TRUE.equals(req.verified()),
                        Boolean.TRUE.equals(req.isDefault()),
                        req.version())));
    }

    @Operation(summary = "删除地址；删除默认地址时最近编辑的地址成为默认")
    @DeleteMapping("/{addressId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable String addressId, HttpServletRequest http) {
        buyers.deleteAddress(Auth.buyer(http).accountId(), parse(addressId));
    }

    @Operation(summary = "校验地址并返回标准化建议；渠道不可用时 skipped = true")
    @PostMapping("/verify")
    VerifyResponse verify(@RequestBody AddressDto address, HttpServletRequest http) {
        Auth.buyer(http);
        BuyerApi.AddressVerifyResult r = buyers.verifyAddress(address.toDomain());
        return new VerifyResponse(
                r.deliverable(),
                r.skipped(),
                AddressDto.of(r.suggested()),
                r.poBox(),
                r.military(),
                r.residential(),
                r.messages());
    }

    private static BuyerApi.Address domain(SaveAddressRequest req) {
        if (req.address() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        return req.address().toDomain();
    }

    private static AddressResponse view(BuyerApi.AddressView v) {
        return new AddressResponse(
                String.valueOf(v.id()),
                AddressDto.of(v.address()),
                v.verified(),
                v.isDefault(),
                v.poBox(),
                v.military(),
                v.version());
    }

    private static long parse(String id) {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
    }
}
