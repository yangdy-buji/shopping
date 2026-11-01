package com.yuanyuan;

import com.yuanyuan.ListingPortDoubles.InMemoryListingCatalog;
import com.yuanyuan.ListingPortDoubles.RecordingListingConverter;
import com.yuanyuan.product.application.listing.ListingCatalogSource;
import com.yuanyuan.product.application.listing.ListingConverter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 切片 3（发品协议）依赖的、由切片 2（类目 / offer / 产品提交）实现的模块内端口的测试替身，让 @SpringBootTest 在切片 2 合并前能启动。
 * 生产实现合并后（同类型 bean 存在）这里不再生效，可删除本类；ListingProtocolIntegrationTest 自带 @Primary 替身，不依赖本类。
 */
@Configuration(proxyBeanMethods = false)
public class PendingSliceStubsListing {

    @Bean
    @ConditionalOnMissingBean(ListingCatalogSource.class)
    InMemoryListingCatalog pendingListingCatalogSource() {
        return new InMemoryListingCatalog();
    }

    @Bean
    @ConditionalOnMissingBean(ListingConverter.class)
    RecordingListingConverter pendingListingConverter() {
        return new RecordingListingConverter();
    }
}
