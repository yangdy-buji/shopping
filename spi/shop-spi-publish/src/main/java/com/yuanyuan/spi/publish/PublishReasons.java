package com.yuanyuan.spi.publish;

/** 发布的原因码（{@code PublishOutcome.Rejected.reasonCode}、{@code PublishStatus.reasonCode}、{@code SpiException.reasonCode}）。 */
public final class PublishReasons {

    /** 内容违反平台政策。 */
    public static final String CONTENT_REJECTED = "CONTENT_REJECTED";
    /** 媒体不合格（比例、尺寸、格式、取不到）。 */
    public static final String MEDIA_INVALID = "MEDIA_INVALID";
    /** 平台或提供方判定重复内容。 */
    public static final String DUPLICATE_CONTENT = "DUPLICATE_CONTENT";
    /** 正文超长等格式问题。 */
    public static final String FORMAT_INVALID = "FORMAT_INVALID";
    /** 提供方上没有连接该平台账号（{@code SpiException.businessRejected} 的原因码，平台据此换提供方）。 */
    public static final String ACCOUNT_NOT_LINKED = "ACCOUNT_NOT_LINKED";
    /** 声明不自洽。 */
    public static final String PROFILE_INCONSISTENT = "PROFILE_INCONSISTENT";
    /** 其他拒绝。 */
    public static final String OTHER = "OTHER";

    private PublishReasons() {}
}
