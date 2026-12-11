package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.common.BizException;
import java.util.List;
import java.util.Objects;

/** 导入的文本与空值处理、错误对应的字段名。 */
final class ImportTexts {

    static final int MAX_TEXT = 255;

    private ImportTexts() {}

    static String fieldOf(BizException e) {
        String code = e.code();
        if (B2bError.B2B_SLUG_TAKEN.code().equals(code)
                || B2bError.B2B_SLUG_RESERVED.code().equals(code)
                || B2bError.B2B_SLUG_LOCKED.code().equals(code)) {
            return "slug";
        }
        if (B2bError.B2B_CATEGORY_NOT_BOUND.code().equals(code)) {
            return "backendCategory";
        }
        if (B2bError.B2B_REF_TAKEN.code().equals(code)) {
            return "ref";
        }
        if (B2bError.B2B_CONFLICT.code().equals(code)) {
            return "conflict";
        }
        if (B2bError.B2B_LISTING_NOT_PUBLISHABLE.code().equals(code)
                || B2bError.B2B_CONTENT_BLOCKED.code().equals(code)) {
            return "content";
        }
        return "error";
    }

    static <T> List<T> list(List<T> in) {
        return in == null ? List.of() : in.stream().filter(Objects::nonNull).toList();
    }

    static List<String> clean(List<String> in) {
        return list(in).stream().map(String::strip).filter(s -> !s.isEmpty()).toList();
    }

    static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    static String nz(String s) {
        return s == null ? "" : s;
    }

    static String strip(String s) {
        return s == null ? "" : s.strip();
    }

    static String cut(String s) {
        return s.length() <= MAX_TEXT ? s : s.substring(0, MAX_TEXT);
    }

    static Bilingual trim(Bilingual b) {
        return b == null ? new Bilingual("", "") : new Bilingual(strip(b.en()), strip(b.zh()));
    }
}
