package com.yuanyuan.channel.logistics.infrastructure;

import com.yuanyuan.channel.logistics.api.AddressVerifier;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** 物流渠道装配：shop.channel.logistics.address-verifier = stub（默认，测试 key 到位前）| easypost。 */
@Configuration(proxyBeanMethods = false)
class LogisticsChannelConfiguration {

    @Bean
    AddressVerifier addressVerifier(
            @Value("${shop.channel.logistics.address-verifier:stub}") String mode,
            @Value("${shop.channel.easypost.base-url:https://api.easypost.com}") String baseUrl,
            @Value("${shop.channel.easypost.api-key:}") String apiKey) {
        if (!"easypost".equals(mode)) {
            return new StubAddressVerifier();
        }
        if (apiKey.isBlank()) {
            throw new IllegalStateException("shop.channel.easypost.api-key must be set when address-verifier=easypost");
        }
        JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
        rf.setReadTimeout(Duration.ofSeconds(3));
        RestClient http = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(rf)
                .defaultHeaders(h -> h.setBasicAuth(apiKey, ""))
                .defaultHeader(HttpHeaders.ACCEPT, "application/json")
                .build();
        return new EasyPostAddressVerifier(http);
    }
}
