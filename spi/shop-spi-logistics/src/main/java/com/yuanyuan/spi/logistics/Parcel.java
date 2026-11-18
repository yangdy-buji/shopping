package com.yuanyuan.spi.logistics;

import java.math.BigDecimal;

/**
 * 包裹：重量盎司、尺寸英寸（尺寸可整体为空）。
 *
 * @param packagingCode 承运商预置包装码，无为空
 */
public record Parcel(
        BigDecimal weightOz, BigDecimal lengthIn, BigDecimal widthIn, BigDecimal heightIn, String packagingCode) {}
