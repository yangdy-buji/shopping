package com.yuanyuan.b2b.domain;

import com.yuanyuan.common.storage.ObjectStorage;
import java.util.regex.Pattern;

/** 站点图片的对象 key（商品展示图、类目封面同一规则）：站点会公开图片，只收公开前缀下的图片，私有对象（售后凭证等）与外链都不行。 */
public final class MediaKeys {

    /** 列宽。 */
    public static final int MAX_LENGTH = 255;

    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9][A-Za-z0-9/_.-]*\\.(webp|jpg|jpeg|png)");

    private MediaKeys() {}

    public static boolean valid(String key) {
        return key != null
                && key.length() <= MAX_LENGTH
                && KEY.matcher(key).matches()
                && !key.contains("..")
                && ObjectStorage.PUBLIC_PREFIXES.stream().anyMatch(key::startsWith);
    }
}
