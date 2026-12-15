package com.xhs.aftersales.agent.tools;

import com.xhs.aftersales.agent.context.ContextLayerManager;
import com.xhs.aftersales.agent.context.LayeredContextState;
import com.xhs.aftersales.domain.entity.AfterSalesTicket;
import com.xhs.aftersales.domain.enums.ActionType;

import java.util.List;
import java.util.Map;

public record HighRiskInvocationContext(
        AfterSalesTicket ticket,
        ActionType actionType,
        String toolName,
        Map<String, Object> proposedParams,
        String evidenceSummary,
        List<Map<String, Object>> messages,
        LayeredContextState layeredContext,
        ContextLayerManager.PromptRenderBundle renderBundle,
        List<Map<String, Object>> toolSummaries,
        Map<String, Object> pendingStateSnapshot,
        int nextStateVersion,
        long customExpireSeconds
) {}
