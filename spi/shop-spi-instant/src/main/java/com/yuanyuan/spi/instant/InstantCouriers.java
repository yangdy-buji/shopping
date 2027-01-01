package com.yuanyuan.spi.instant;

/** 运力的标准码。包负责与服务商自己的编码互转；没列出的运力原样使用服务商的编码。 */
public final class InstantCouriers {

    /** 顺丰同城。 */
    public static final String SF_INTRA_CITY = "SF_INTRA_CITY";

    /** 闪送。 */
    public static final String SHANSONG = "SHANSONG";

    /** 达达。 */
    public static final String DADA = "DADA";

    /** UU 跑腿。 */
    public static final String UU = "UU";

    /** 蜂鸟。 */
    public static final String FENGNIAO = "FENGNIAO";

    private InstantCouriers() {}
}
