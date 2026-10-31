package com.yuanyuan.common.config;

import java.time.Duration;
import org.springframework.boot.convert.DurationStyle;

final class DurationParser {
    private DurationParser() {}

    static Duration parse(String value) {
        return DurationStyle.detectAndParse(value);
    }
}
