package com.xhs.aftersales;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xhs.aftersales.agent.context.DeterministicJsonSerializer;
import com.xhs.aftersales.config.AfterSalesProperties;
import com.xhs.aftersales.domain.enums.TicketStatus;
import com.xhs.aftersales.security.JwtTokenService;
import com.xhs.aftersales.security.UnauthorizedException;
import com.xhs.aftersales.statemachine.IllegalStateTransitionException;
import com.xhs.aftersales.statemachine.TicketStateMachine;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CoreUnitTest {

    @Test
    void testTicketStateMachineRejectsIllegalTransitions() {
        TicketStateMachine sm = new TicketStateMachine();
        sm.assertTransition(TicketStatus.CREATED, TicketStatus.AGENT_ANALYZING);
        sm.assertTransition(TicketStatus.AGENT_ANALYZING, TicketStatus.PENDING_APPROVAL);
        sm.assertTransition(TicketStatus.PENDING_APPROVAL, TicketStatus.EXECUTING);
        sm.assertTransition(TicketStatus.EXECUTING, TicketStatus.COMPLETED);

        assertThatThrownBy(() -> sm.assertTransition(TicketStatus.CREATED, TicketStatus.EXECUTING))
                .isInstanceOf(IllegalStateTransitionException.class);
        assertThatThrownBy(() -> sm.assertTransition(TicketStatus.EXPIRED, TicketStatus.EXECUTING))
                .isInstanceOf(IllegalStateTransitionException.class);
        assertThatThrownBy(() -> sm.assertTransition(TicketStatus.REJECTED, TicketStatus.COMPLETED))
                .isInstanceOf(IllegalStateTransitionException.class);
    }

    @Test
    void testDeterministicJsonSerializerInvariance() {
        DeterministicJsonSerializer serializer = new DeterministicJsonSerializer();

        Map<String, Object> nested1 = new LinkedHashMap<>();
        nested1.put("b", new BigDecimal("19.90"));
        nested1.put("a", "ok");
        Map<String, Object> outer1 = new LinkedHashMap<>();
        outer1.put("z", nested1);
        outer1.put("m", 10);

        Map<String, Object> nested2 = new LinkedHashMap<>();
        nested2.put("a", "ok");
        nested2.put("b", new BigDecimal("19.9"));
        Map<String, Object> outer2 = new LinkedHashMap<>();
        outer2.put("m", 10);
        outer2.put("z", nested2);

        String j1 = serializer.toCanonicalJson(outer1);
        String j2 = serializer.toCanonicalJson(outer2);
        assertThat(j1).isEqualTo(j2);
        assertThat(serializer.sha256Hex(j1)).isEqualTo(serializer.sha256Hex(j2));
        assertThat(serializer.longestCommonPrefixBytes("abcdef", "abcxyz")).isEqualTo(3);
    }

    @Test
    void testJwtTokenTamperAndRoleValidation() {
        AfterSalesProperties props = new AfterSalesProperties();
        JwtTokenService jwt = new JwtTokenService(props, new ObjectMapper());

        String token = jwt.issueToken(1001L, "USER");
        JwtTokenService.JwtPrincipal principal = jwt.parseAndVerify(token);
        assertThat(principal.userId()).isEqualTo(1001L);
        assertThat(principal.role()).isEqualTo("USER");

        String tampered = token.substring(0, token.length() - 3) + "xyz";
        assertThatThrownBy(() -> jwt.parseAndVerify(tampered))
                .isInstanceOf(UnauthorizedException.class);
        assertThatThrownBy(() -> jwt.issueToken(1001L, "ADMIN"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
