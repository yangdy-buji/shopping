package com.yuanyuan.plugin.messagingsmtp;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import java.util.LinkedHashMap;
import java.util.Map;

/** 单测用的调用上下文：连接参数里的发件人（迁移前是 {@code SmtpEmailProvider} 的构造参数）。 */
final class SmtpTestContexts {

    private SmtpTestContexts() {}

    static CallContext ctx(String from, String marketingFrom) {
        Map<String, String> settings = new LinkedHashMap<>();
        settings.put("host", "127.0.0.1");
        settings.put("from", from);
        settings.put("marketing-from", marketingFrom);
        return TckCallContexts.of(Map.of(), settings);
    }
}
