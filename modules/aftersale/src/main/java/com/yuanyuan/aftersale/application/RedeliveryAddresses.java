package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleBuyerApi.RedeliveryAddress;
import com.yuanyuan.aftersale.infrastructure.RedeliveryMapper;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 退回发件人改地址重发的新地址（变更 iteration-4 #382）：买家选择时加密写入 aftersale_order.reship_ship_to，补发建单（含补偿任务重试）时解密交给履约。
 * 明文只在内存中出现，不进日志与事件。
 */
@Component
class RedeliveryAddresses {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final RedeliveryMapper mapper;
    private final SecretCipher cipher;
    private final Clock clock;

    RedeliveryAddresses(RedeliveryMapper mapper, @Lazy SecretCipher cipher, Clock clock) {
        this.mapper = mapper;
        this.cipher = cipher;
        this.clock = clock;
    }

    void save(String aftersaleNo, RedeliveryAddress a) {
        byte[] plain = JSON.writeValueAsString(a).getBytes(StandardCharsets.UTF_8);
        mapper.save(aftersaleNo, cipher.encrypt(plain), LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
    }

    /** 没有另填地址时返回 null（履约沿用原收货地址）。 */
    PostalAddressDto load(String aftersaleNo) {
        RedeliveryMapper.CipherRow row = mapper.load(aftersaleNo);
        byte[] c = row == null ? null : row.reshipShipTo;
        if (c == null || c.length == 0) {
            return null;
        }
        RedeliveryAddress a =
                JSON.readValue(new String(cipher.decrypt(c), StandardCharsets.UTF_8), RedeliveryAddress.class);
        return new PostalAddressDto(
                a.name(),
                null,
                a.street1(),
                a.street2(),
                a.city(),
                a.state(),
                a.zip(),
                a.country() == null || a.country().isBlank() ? "US" : a.country(),
                a.phone(),
                a.district(),
                a.regionCode());
    }
}
