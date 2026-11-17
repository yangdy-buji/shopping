package com.yuanyuan.trade.domain;

import com.yuanyuan.spi.BizIdentity;
import java.util.Collection;
import java.util.List;

/**
 * 父单级事件的业务身份（平台 SPI 计划 A3，变更 platform-spi #11）：一笔结算可拆出不同业务身份的子单（如实物 {@code self.vsmall.2c} 与服务券
 * {@code voucher.self.vsmall.2c}），父单级事件（OrderCreated、OrderAddressChanged）只带一个 bizCode，取各子单身份的最近公共祖先
 * （上例为 {@code self.vsmall.2c}）；子单相同时即为该身份。只做传递，不参与任何业务判断。
 */
public final class BizCodes {

    private BizCodes() {}

    /** 最近公共祖先；空串（A3 之前的存量）忽略；全部为空或没有公共祖先时返回空串。 */
    public static String commonAncestor(Collection<String> codes) {
        List<String> present =
                codes.stream().filter(c -> c != null && !c.isBlank()).distinct().toList();
        if (present.isEmpty()) {
            return "";
        }
        if (present.size() == 1) {
            return present.get(0);
        }
        List<List<String>> chains = present.stream()
                .map(c -> BizIdentity.of(c).chain().stream()
                        .map(BizIdentity::code)
                        .toList())
                .toList();
        for (String candidate : chains.get(0)) {
            if (chains.stream().allMatch(ch -> ch.contains(candidate))) {
                return candidate;
            }
        }
        return "";
    }
}
