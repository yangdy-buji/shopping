package com.yuanyuan.product.application.offer;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.yuanyuan.common.BizException;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.application.catalog.CategoryService;
import com.yuanyuan.product.application.catalog.FrontendCategoryService;
import com.yuanyuan.product.application.catalog.ProductLibraryService;
import com.yuanyuan.product.infrastructure.catalog.CategoryMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.WarrantyTermsMapper;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

/** 内部批量读接口的条数上限：资源 key 与英文文案（提示文案 I18N 第二阶段 · X 组，变更 iteration-4 #260–#264）。 */
class OfferInternalBatchLimitTest {

    private final OfferInternalService service = new OfferInternalService(
            mock(OfferMapper.class),
            mock(ProductMapper.class),
            mock(CategoryMapper.class),
            mock(WarrantyTermsMapper.class),
            mock(ProductLibraryService.class),
            mock(CategoryService.class),
            mock(FrontendCategoryService.class),
            mock(ProductSupport.class),
            mock(com.yuanyuan.product.infrastructure.offer.OfferServiceMapper.class),
            mock(com.yuanyuan.product.infrastructure.price.OfferDailySalesMapper.class),
            mock(com.yuanyuan.config.api.ExtDefinitionQueryApi.class),
            mock(com.yuanyuan.product.application.listing.ComplianceRuleBook.class));

    private static final List<Long> TOO_MANY =
            LongStream.rangeClosed(1, 201).boxed().toList();

    @Test
    void batchLimits() {
        assertThatThrownBy(() -> service.batchGetOfferSnapshot(TOO_MANY))
                .isInstanceOf(BizException.class)
                .hasMessage("At most 200 offers per call.")
                .extracting(e -> ((BizException) e).messageKey())
                .isEqualTo("COMMON_INVALID_ARGUMENT.product.offerBatchLimit");
        assertThatThrownBy(() -> service.getProductsForIndex(TOO_MANY))
                .isInstanceOf(BizException.class)
                .hasMessage("At most 200 products per call.")
                .extracting(e -> ((BizException) e).messageKey())
                .isEqualTo("COMMON_INVALID_ARGUMENT.product.productBatchLimit");
    }
}
