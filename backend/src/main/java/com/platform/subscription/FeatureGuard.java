package com.platform.subscription;

import com.platform.common.security.Actor;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.Advisor;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.ComposablePointcut;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.annotation.AnnotationMatchingPointcut;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.authorization.method.AuthorizationInterceptorsOrder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** Enforces {@link RequiresFeature}, just after the permission check: people learn about plans only for things they may do. */
@Configuration
class FeatureGuard {
    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static Advisor requiresFeatureAdvisor(ObjectProvider<Entitlements> entitlements) {
        ComposablePointcut annotated = new ComposablePointcut(AnnotationMatchingPointcut.forClassAnnotation(RequiresFeature.class))
                .union(AnnotationMatchingPointcut.forMethodAnnotation(RequiresFeature.class));
        MethodInterceptor check = call -> {
            Class<?> type = AopUtils.getTargetClass(call.getThis());
            RequiresFeature needed = AnnotatedElementUtils.findMergedAnnotation(call.getMethod(), RequiresFeature.class);
            if (needed == null) {
                needed = AnnotatedElementUtils.findMergedAnnotation(type, RequiresFeature.class);
            }
            boolean reading = RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes web && "GET".equals(web.getRequest().getMethod());
            entitlements.getObject().require(Actor.current().tenant(), needed.value(), !reading && !needed.finishesOpenWork());
            return call.proceed();
        };
        DefaultPointcutAdvisor advisor = new DefaultPointcutAdvisor(annotated, check);
        advisor.setOrder(AuthorizationInterceptorsOrder.PRE_AUTHORIZE.getOrder() + 10);
        return advisor;
    }
}
