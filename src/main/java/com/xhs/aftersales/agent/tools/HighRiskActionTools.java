package com.xhs.aftersales.agent.tools;

import com.xhs.aftersales.agent.interceptor.HighRiskToolInterceptor;
import com.xhs.aftersales.domain.enums.RiskLevel;
import org.springframework.stereotype.Service;

@Service
public class HighRiskActionTools {

    @ToolRisk(RiskLevel.HIGH)
    public HighRiskToolInterceptor.InterceptResult submitRefund(HighRiskInvocationContext ctx) {
        throw new UnsupportedOperationException("High-risk tool submitRefund MUST be intercepted by HighRiskToolRiskAspect");
    }

    @ToolRisk(RiskLevel.HIGH)
    public HighRiskToolInterceptor.InterceptResult reissueCoupon(HighRiskInvocationContext ctx) {
        throw new UnsupportedOperationException("High-risk tool reissueCoupon MUST be intercepted by HighRiskToolRiskAspect");
    }

    @ToolRisk(RiskLevel.HIGH)
    public HighRiskToolInterceptor.InterceptResult reissueDeliveryLink(HighRiskInvocationContext ctx) {
        throw new UnsupportedOperationException("High-risk tool reissueDeliveryLink MUST be intercepted by HighRiskToolRiskAspect");
    }
}
