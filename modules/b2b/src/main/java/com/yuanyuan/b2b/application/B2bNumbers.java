package com.yuanyuan.b2b.application;

import com.yuanyuan.common.id.IdGenerator;
import java.util.Locale;
import org.springframework.stereotype.Component;

/** 对外编号：前缀 + 雪花 id 的 36 进制。 */
@Component
class B2bNumbers {

    private final IdGenerator ids;

    B2bNumbers(IdGenerator ids) {
        this.ids = ids;
    }

    String inquiryNo() {
        return no("IQ");
    }

    String opportunityNo() {
        return no("OP");
    }

    String quoteNo() {
        return no("QT");
    }

    private String no(String prefix) {
        return prefix + Long.toString(ids.nextId(), 36).toUpperCase(Locale.ROOT);
    }
}
