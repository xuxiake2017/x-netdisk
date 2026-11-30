package group.xuxiake.web.configuration;

import lombok.extern.slf4j.Slf4j;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;
import org.springframework.transaction.interceptor.TransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import javax.annotation.Resource;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * 在应用启动后检查事务 Service 是否真正挂载了事务拦截器。
 */
@Slf4j
@Component
public class TransactionProxyVerifier implements SmartInitializingSingleton {

    @Resource
    private ListableBeanFactory beanFactory;
    @Resource
    private TransactionAttributeSource transactionAttributeSource;

    @Override
    public void afterSingletonsInstantiated() {
        List<String> invalidBeans = new ArrayList<>();
        int transactionBeanCount = 0;
        for (String beanName : beanFactory.getBeanNamesForAnnotation(Service.class)) {
            Object bean = beanFactory.getBean(beanName);
            Class<?> targetClass = AopProxyUtils.ultimateTargetClass(bean);
            if (!hasTransactionalMethod(targetClass)) {
                continue;
            }
            transactionBeanCount++;
            if (!hasTransactionInterceptor(bean)) {
                invalidBeans.add(beanName + "(" + targetClass.getName() + ")");
            }
        }
        if (!invalidBeans.isEmpty()) {
            throw new IllegalStateException("事务代理未生效: " + String.join(", ", invalidBeans));
        }
        log.info("事务代理检查通过: transactionServiceCount={}", transactionBeanCount);
    }

    private boolean hasTransactionalMethod(Class<?> targetClass) {
        for (Method method : targetClass.getMethods()) {
            if (transactionAttributeSource.getTransactionAttribute(method, targetClass) != null) {
                return true;
            }
        }
        return false;
    }

    private boolean hasTransactionInterceptor(Object bean) {
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Object current = bean;
        while (current instanceof Advised && visited.add(current)) {
            Advised advised = (Advised) current;
            for (org.springframework.aop.Advisor advisor : advised.getAdvisors()) {
                if (advisor.getAdvice() instanceof TransactionInterceptor) {
                    return true;
                }
            }
            try {
                current = advised.getTargetSource().getTarget();
            } catch (Exception e) {
                log.error("获取代理目标失败", e);
                return false;
            }
        }
        return false;
    }
}
