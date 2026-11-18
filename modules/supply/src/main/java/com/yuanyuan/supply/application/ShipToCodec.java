package com.yuanyuan.supply.application;

import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.spi.supply.ShipTo;
import com.yuanyuan.supply.api.ShipToDto;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 收件信息加解密（AES-GCM，common 的数据密钥，同履约收件信息）与契约模型转换。明文只在内存里、只交给接入包。 */
@Component
public class ShipToCodec {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final SecretCipher cipher;

    public ShipToCodec(@Lazy SecretCipher cipher) {
        this.cipher = cipher;
    }

    public byte[] encrypt(ShipToDto s) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("name", s.name());
        m.put("phone", s.phone());
        m.put("email", s.email());
        m.put("line1", s.line1());
        m.put("line2", s.line2());
        m.put("city", s.city());
        m.put("state", s.state());
        m.put("postalCode", s.postalCode());
        m.put("country", s.country());
        return cipher.encrypt(JSON.writeValueAsString(m).getBytes(StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    public ShipToDto decrypt(byte[] enc) {
        Map<String, String> m = JSON.readValue(new String(cipher.decrypt(enc), StandardCharsets.UTF_8), Map.class);
        return new ShipToDto(
                m.get("name"),
                m.get("phone"),
                m.get("email"),
                m.get("line1"),
                m.get("line2"),
                m.get("city"),
                m.get("state"),
                m.get("postalCode"),
                m.get("country"));
    }

    public static ShipTo toContract(ShipToDto s) {
        return new ShipTo(
                s.name(), s.phone(), s.email(), s.line1(), s.line2(), s.city(), s.state(), s.postalCode(), s.country());
    }

    public static String zip3(ShipToDto s) {
        String zip = s.postalCode() == null ? "" : s.postalCode().trim();
        return zip.length() >= 3 ? zip.substring(0, 3) : null;
    }
}
