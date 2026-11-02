package com.yuanyuan;

import com.yuanyuan.fulfillment.api.FulfillmentApi;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 迭代 3 切片 4（资金与交易收尾）的并行替身：履约切片 1 尚未实现的 FulfillmentApi 契约方法（fulfill、checkAddressModifiable、updateReceiver、
 * verifyAddress、listDeliveries、listPackages）。履约已有真实 Bean（迭代 2 的运费计算），ConditionalOnMissingBean 替身不会生效，
 * 所以这里用 BeanPostProcessor 给 FulfillmentApi Bean 套一层 Spring AOP 代理：真实实现抛“iteration 3 contract”UnsupportedOperationException
 * 时才改由 {@link Fake} 应答，已实现的方法照常转发（AopUtils.getTargetClass 仍是真实实现类）。合并切片 1 后由协调人删除。
 */
@Configuration(proxyBeanMethods = false)
public class PendingI3StubsSettleTrade {

    @Bean
    static BeanPostProcessor pendingI3SettleTradeFulfillmentWrapper() {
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
                        if (e.getMessage() == null || !e.getMessage().startsWith("iteration 3 contract")) {
                            throw e;
                        }
                        return invocation.getMethod().invoke(Fake.INSTANCE, invocation.getArguments());
                    }
                });
                return pf.getProxy();
            }
        };
    }

    /** 可控替身：记录建单与改地址调用；测试可设置不可改地址的子单、改地址失败原因。 */
    public static final class Fake implements FulfillmentApi {
        public static final Fake INSTANCE = new Fake();

        public final List<FulfillCommand> fulfilled = new CopyOnWriteArrayList<>();
        public final List<UpdateReceiverCommand> receiverUpdates = new CopyOnWriteArrayList<>();
        public final Set<String> notModifiable = ConcurrentHashMap.newKeySet();
        public final Map<String, String> updateFailures = new ConcurrentHashMap<>();
        public final Map<String, List<DeliveryView>> deliveries = new ConcurrentHashMap<>();

        @Override
        public List<FreightQuote> calculateFreight(List<FreightQuery> queries) {
            throw new UnsupportedOperationException("real implementation only");
        }

        @Override
        public DeliveryEstimate estimateDelivery(EstimateDeliveryQuery query) {
            throw new UnsupportedOperationException("real implementation only");
        }

        @Override
        public AddressCheckView verifyAddress(PostalAddressDto address) {
            return new AddressCheckView(true, address, false, false, null, List.of());
        }

        @Override
        public FulfillmentView fulfill(FulfillCommand cmd) {
            fulfilled.add(cmd);
            return new FulfillmentView(
                    "FF" + cmd.orderNo(),
                    cmd.orderNo(),
                    cmd.periodNo(),
                    cmd.fulfillmentType(),
                    "PENDING",
                    List.of("DO" + cmd.orderNo()));
        }

        @Override
        public List<DeliveryView> listDeliveries(String orderNo) {
            return deliveries.getOrDefault(orderNo, List.of());
        }

        @Override
        public List<PackageView> listPackages(String orderNo) {
            return List.of();
        }

        @Override
        public boolean checkAddressModifiable(String orderNo) {
            return !notModifiable.contains(orderNo);
        }

        @Override
        public UpdateReceiverResult updateReceiver(UpdateReceiverCommand cmd) {
            receiverUpdates.add(cmd);
            String fail = updateFailures.get(cmd.orderNo());
            return fail == null
                    ? new UpdateReceiverResult(true, null, List.of())
                    : new UpdateReceiverResult(false, fail, List.of());
        }

        public void reset() {
            fulfilled.clear();
            receiverUpdates.clear();
            notModifiable.clear();
            updateFailures.clear();
            deliveries.clear();
        }
    }
}
