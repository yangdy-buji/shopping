package com.yuanyuan.channel.open.infrastructure;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 阿里云验证码 2.0（中国站，cn-#98）：prefix 与 sceneId 是公开值，下发给浏览器；AccessKey 只在服务端。
 *
 * @param prefix 控制台“概览”页的身份标
 * @param sceneId 场景 ID
 */
@ConfigurationProperties("shop.channel.aliyun-captcha")
record AliyunCaptchaProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("") String prefix,
        @DefaultValue("") String sceneId,
        @DefaultValue("") String accessKeyId,
        @DefaultValue("") String accessKeySecret,

        @DefaultValue("https://captcha.cn-shanghai.aliyuncs.com")
        String endpoint,

        @DefaultValue("PT2S") Duration connectTimeout,
        @DefaultValue("PT3S") Duration readTimeout) {

    @Override
    public String toString() {
        return "AliyunCaptchaProperties[enabled=" + enabled + ", sceneId=" + sceneId + "]";
    }
}
