package org.javaup.observability;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.*;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Outside Spring's default transaction advisor, so commit/rollback is part of the observation. */
@Aspect
@Component
@Order(Ordered.HIGHEST_PRECEDENCE+100)
public class ConsumeTransactionMetrics {
    @Around("execution(public * org.javaup.seckill.CoreOrderTransactionService.consume(..))")
    public Object observe(ProceedingJoinPoint invocation) throws Throwable {
        try(var timing=ConsumeObservation.phase(ConsumeObservation.Phase.TRANSACTION)) {
            Object result=invocation.proceed();timing.returned();return result;
        }
    }
}
