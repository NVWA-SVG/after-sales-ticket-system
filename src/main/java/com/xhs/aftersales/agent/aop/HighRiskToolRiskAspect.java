package com.xhs.aftersales.agent.aop;

import com.xhs.aftersales.agent.interceptor.HighRiskToolInterceptor;
import com.xhs.aftersales.agent.tools.HighRiskInvocationContext;
import com.xhs.aftersales.agent.tools.ToolRisk;
import com.xhs.aftersales.domain.enums.RiskLevel;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Aspect
@Component
public class HighRiskToolRiskAspect {

    private static final Logger log = LoggerFactory.getLogger(HighRiskToolRiskAspect.class);

    private final HighRiskToolInterceptor highRiskToolInterceptor;

    public HighRiskToolRiskAspect(HighRiskToolInterceptor highRiskToolInterceptor) {
        this.highRiskToolInterceptor = highRiskToolInterceptor;
    }

    @Around("@annotation(toolRisk)")
    public Object interceptByRiskLevel(ProceedingJoinPoint joinPoint, ToolRisk toolRisk) throws Throwable {
        if (toolRisk.value() != RiskLevel.HIGH) {
            return joinPoint.proceed();
        }
        HighRiskInvocationContext ctx = extractContext(joinPoint.getArgs());
        if (ctx == null) {
            throw new IllegalStateException("High-risk tool invocation missing HighRiskInvocationContext");
        }
        log.info("Spring AOP intercepted high-risk tool={} ticketId={} action={}",
                ctx.toolName(), ctx.ticket().getTicketId(), ctx.actionType());

        // Never call joinPoint.proceed() for RiskLevel.HIGH tools: suspend into HITL checkpoint instead
        return highRiskToolInterceptor.interceptAndSuspend(
                ctx.ticket(),
                ctx.actionType(),
                ctx.toolName(),
                ctx.proposedParams(),
                ctx.evidenceSummary(),
                ctx.messages(),
                ctx.layeredContext(),
                ctx.renderBundle(),
                ctx.toolSummaries(),
                ctx.pendingStateSnapshot(),
                ctx.nextStateVersion(),
                ctx.customExpireSeconds()
        );
    }

    private HighRiskInvocationContext extractContext(Object[] args) {
        if (args == null) {
            return null;
        }
        for (Object arg : args) {
            if (arg instanceof HighRiskInvocationContext ctx) {
                return ctx;
            }
        }
        return null;
    }
}
