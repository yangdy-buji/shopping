package com.yuanyuan.web.admin;

import com.yuanyuan.common.config.SysConfig;
import org.springframework.stereotype.Component;

/**
 * 同步导出的行数上限（全局 review 决定 5，变更 iteration-5 #823）：导出是同步生成的，行数上限放运行参数
 * {@code admin.export.max-rows}（缺省 10000，后台“系统设置 / 参数”可调，即时生效）。超出上限时各导出接口照旧提示缩小筛选范围。
 * 配置为空、非数字或不在 1–{@value #HARD_MAX} 内时用缺省值：上限写错不应该让导出不可用，也不允许配成无界。
 */
@Component
public class ExportLimits {

    public static final String KEY = "admin.export.max-rows";
    public static final int DEFAULT_MAX_ROWS = 10_000;
    /** 同步生成能承受的硬上限；再多应走异步导出（二期）。 */
    public static final int HARD_MAX = 200_000;

    private final SysConfig config;

    public ExportLimits(SysConfig config) {
        this.config = config;
    }

    public int maxRows() {
        try {
            int v = config.getInt(KEY, DEFAULT_MAX_ROWS);
            return v >= 1 && v <= HARD_MAX ? v : DEFAULT_MAX_ROWS;
        } catch (NumberFormatException e) {
            return DEFAULT_MAX_ROWS;
        }
    }
}
