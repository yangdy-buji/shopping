package com.yuanyuan.b2b.domain;

import com.yuanyuan.b2b.api.PublishFailCode;

/** 一次发布失败的分类与说明；说明会给后台看，不含地址、密钥与异常原文。 */
public class PublishFailure extends RuntimeException {

    /** b2b_publish_run.fail_reason 列宽。 */
    public static final int MAX_REASON = 255;

    private final PublishFailCode code;
    private final String detail;

    public PublishFailure(PublishFailCode code, String detail) {
        super(code + (detail == null || detail.isEmpty() ? "" : ": " + detail));
        this.code = code;
        this.detail = detail == null ? "" : detail;
    }

    public PublishFailCode code() {
        return code;
    }

    public String detail() {
        return detail;
    }

    /** 落库的形式 “CODE: 说明”，截到列宽。 */
    public String reason() {
        String s = detail.isEmpty() ? code.name() : code.name() + ": " + detail;
        return s.length() <= MAX_REASON ? s : s.substring(0, MAX_REASON);
    }
}
