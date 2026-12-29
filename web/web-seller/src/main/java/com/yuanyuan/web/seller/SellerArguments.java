package com.yuanyuan.web.seller;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Quantity;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

final class SellerArguments {

    static final int MAX_BATCH = 100;

    private SellerArguments() {}

    static long id(String v) {
        try {
            return Long.parseLong(v == null ? "" : v.strip());
        } catch (NumberFormatException e) {
            throw invalid();
        }
    }

    static Long optionalId(String v) {
        return v == null || v.isBlank() ? null : id(v);
    }

    /** 批量操作的 id：1–100 个，去重。 */
    static List<Long> ids(List<String> in) {
        if (in == null || in.isEmpty() || in.size() > MAX_BATCH) {
            throw invalid();
        }
        return in.stream().map(SellerArguments::id).distinct().toList();
    }

    static BigDecimal decimal(String v) {
        try {
            return new BigDecimal(v == null ? "" : v.strip());
        } catch (NumberFormatException e) {
            throw invalid();
        }
    }

    static Quantity quantity(String v) {
        try {
            return new Quantity(decimal(v));
        } catch (IllegalArgumentException e) {
            throw invalid();
        }
    }

    static <E extends Enum<E>> E enumOf(Class<E> type, String v) {
        try {
            return Enum.valueOf(type, v == null ? "" : v.strip());
        } catch (IllegalArgumentException e) {
            throw invalid();
        }
    }

    static <E extends Enum<E>> E optionalEnum(Class<E> type, String v) {
        return v == null || v.isBlank() ? null : enumOf(type, v);
    }

    /** 各领域的幂等键全站共用一张表：前面加商家 id 再取摘要，商家之间不会撞，长度也固定。 */
    static String requestId(long sellerId, String key) {
        if (key == null || key.isBlank()) {
            return UUID.randomUUID().toString();
        }
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest((sellerId + ":" + key.strip()).getBytes(StandardCharsets.UTF_8));
            return "s-" + HexFormat.of().formatHex(d, 0, 24);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static BizException invalid() {
        return new BizException(CommonError.COMMON_INVALID_ARGUMENT);
    }
}
