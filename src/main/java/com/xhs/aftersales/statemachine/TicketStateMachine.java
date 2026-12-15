package com.xhs.aftersales.statemachine;

import com.xhs.aftersales.domain.enums.TicketStatus;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

@Component
public class TicketStateMachine {

    private static final Map<TicketStatus, Set<TicketStatus>> ALLOWED_TRANSITIONS = new EnumMap<>(TicketStatus.class);

    static {
        ALLOWED_TRANSITIONS.put(TicketStatus.CREATED, EnumSet.of(
                TicketStatus.AGENT_ANALYZING
        ));
        ALLOWED_TRANSITIONS.put(TicketStatus.AGENT_ANALYZING, EnumSet.of(
                TicketStatus.AGENT_ANALYZING,
                TicketStatus.PENDING_APPROVAL,
                TicketStatus.COMPLETED
        ));
        ALLOWED_TRANSITIONS.put(TicketStatus.PENDING_APPROVAL, EnumSet.of(
                TicketStatus.EXECUTING,
                TicketStatus.REJECTED,
                TicketStatus.EXPIRED
        ));
        ALLOWED_TRANSITIONS.put(TicketStatus.EXECUTING, EnumSet.of(
                TicketStatus.COMPLETED,
                TicketStatus.EXECUTION_FAILED
        ));
        ALLOWED_TRANSITIONS.put(TicketStatus.COMPLETED, EnumSet.of(
                TicketStatus.AGENT_ANALYZING
        ));
        ALLOWED_TRANSITIONS.put(TicketStatus.REJECTED, EnumSet.noneOf(TicketStatus.class));
        ALLOWED_TRANSITIONS.put(TicketStatus.EXPIRED, EnumSet.noneOf(TicketStatus.class));
        ALLOWED_TRANSITIONS.put(TicketStatus.EXECUTION_FAILED, EnumSet.noneOf(TicketStatus.class));
    }

    public void assertTransition(TicketStatus from, TicketStatus to) {
        if (from == null || to == null) {
            throw new IllegalStateTransitionException("Ticket state cannot be null: from=" + from + ", to=" + to);
        }
        Set<TicketStatus> allowed = ALLOWED_TRANSITIONS.getOrDefault(from, EnumSet.noneOf(TicketStatus.class));
        if (!allowed.contains(to)) {
            throw new IllegalStateTransitionException(
                    "Illegal ticket state transition: " + from + " -> " + to
            );
        }
    }
}
