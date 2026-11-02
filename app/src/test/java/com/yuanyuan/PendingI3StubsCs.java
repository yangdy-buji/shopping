package com.yuanyuan;

import com.yuanyuan.aftersale.api.AftersaleQueryApi;
import com.yuanyuan.aftersale.api.AftersaleSummaryView;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 迭代 3 切片 5（客服）的并行替身，合并售后与履约切片后由协调人删除：
 * <ul>
 *   <li>{@link AftersaleQueryApi}（售后切片 3 尚未合并）：按订单号返回测试放入的售后摘要（{@link #AFTERSALES}）</li>
 *   <li>{@link FulfillmentApi#listPackages}（履约切片 1 尚未合并，履约已有真实 Bean，ConditionalOnMissingBean 不生效）：用 BeanPostProcessor
 *       套一层代理，只在真实实现抛 “iteration 3 contract” 时由 {@link #PACKAGES} 应答，其余方法照常转发。类名与 PendingI3StubsSettleTrade 的
 *       包装器不同，合并后两层包装各自只兜自己的方法</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class PendingI3StubsCs {

    /** 订单号 → 售后摘要（测试可写）。 */
    public static final Map<String, List<AftersaleSummaryView>> AFTERSALES = new ConcurrentHashMap<>();

    /** 订单号 → 包裹（测试可写）。 */
    public static final Map<String, List<FulfillmentApi.PackageView>> PACKAGES = new ConcurrentHashMap<>();

    @Bean
    @ConditionalOnMissingBean(AftersaleQueryApi.class)
    AftersaleQueryApi pendingCsAftersaleQueryApi() {
        return new AftersaleQueryApi() {
            @Override
            public List<AftersaleSummaryView> listByOrder(String orderNo) {
                return AFTERSALES.getOrDefault(orderNo, List.of());
            }

            @Override
            public Optional<AftersaleSummaryView> find(String aftersaleNo) {
                return AFTERSALES.values().stream()
                        .flatMap(List::stream)
                        .filter(a -> a.aftersaleNo().equals(aftersaleNo))
                        .findFirst();
            }
        };
    }

    @Bean
    static BeanPostProcessor pendingI3CsFulfillmentPackagesWrapper() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (!(bean instanceof FulfillmentApi)) {
                    return bean;
                }
                ProxyFactory pf = new ProxyFactory(bean);
                pf.setProxyTargetClass(true);
                pf.addAdvice((MethodInterceptor) invocation -> {
                    try {
                        return invocation.proceed();
                    } catch (UnsupportedOperationException e) {
                        if (!"listPackages".equals(invocation.getMethod().getName())
                                || e.getMessage() == null
                                || !e.getMessage().startsWith("iteration 3 contract")) {
                            throw e;
                        }
                        return PACKAGES.getOrDefault((String) invocation.getArguments()[0], List.of());
                    }
                });
                return pf.getProxy();
            }
        };
    }
}
