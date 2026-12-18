package com.xhs.aftersales;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.xhs.aftersales.agent.AgentOrchestratorService;
import com.xhs.aftersales.domain.entity.AfterSalesTicket;
import com.xhs.aftersales.domain.entity.AuditLog;
import com.xhs.aftersales.domain.enums.TicketStatus;
import com.xhs.aftersales.infra.lock.LocalDistributedLockAdapter;
import com.xhs.aftersales.mapper.AfterSalesTicketMapper;
import com.xhs.aftersales.mapper.AgentCheckpointMapper;
import com.xhs.aftersales.mapper.ApprovalTaskMapper;
import com.xhs.aftersales.mapper.AuditLogMapper;
import com.xhs.aftersales.mapper.ExecutionLedgerMapper;
import com.xhs.aftersales.security.JwtTokenService;
import com.xhs.aftersales.service.ApprovalService;
import com.xhs.aftersales.service.MockPaymentService;
import com.xhs.aftersales.service.SseHubService;
import com.xhs.aftersales.service.TicketService;
import com.xhs.aftersales.text2sql.SqlSecurityReviewer;
import com.xhs.aftersales.text2sql.Text2SqlSecurityException;
import com.xhs.aftersales.text2sql.model.CompiledSql;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class Text2SqlAcceptanceTest {

    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE =
            new ParameterizedTypeReference<>() {};

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private TicketService ticketService;
    @Autowired
    private ApprovalService approvalService;
    @Autowired
    private JwtTokenService jwtTokenService;
    @Autowired
    private MockPaymentService mockPaymentService;
    @Autowired
    private SseHubService sseHubService;
    @Autowired
    private LocalDistributedLockAdapter localLockAdapter;
    @Autowired
    private SqlSecurityReviewer sqlSecurityReviewer;
    @Autowired
    private AfterSalesTicketMapper ticketMapper;
    @Autowired
    private ApprovalTaskMapper approvalMapper;
    @Autowired
    private AgentCheckpointMapper checkpointMapper;
    @Autowired
    private ExecutionLedgerMapper ledgerMapper;
    @Autowired
    private AuditLogMapper auditLogMapper;

    @BeforeEach
    void setUp() {
        auditLogMapper.delete(null);
        ledgerMapper.delete(null);
        approvalMapper.delete(null);
        checkpointMapper.delete(null);
        ticketMapper.delete(null);
        mockPaymentService.resetStats();
        sseHubService.clearAll();
        localLockAdapter.clearAll();
    }

    @Test
    @SuppressWarnings("unchecked")
    void testEvaluationBenchmarkSyntaxAndExecutionAccuracy100Percent() throws InterruptedException {
        // Seed realistic tickets: 1 approved refund (Grade 3, 39.90), 1 rejected refund (Grade 2, downloaded/excess), 1 consult completed
        AfterSalesTicket t1 = ticketService.createTicket(1001L, "XHS20261201001");
        AgentOrchestratorService.AgentHandleResult r1 = ticketService.chat(t1.getTicketId(), "未下载课件申请全额退款", 0);
        approvalService.approve(r1.approvalId(), 9001L, null);
        waitForTicketStatus(t1.getTicketId(), TicketStatus.COMPLETED);

        AfterSalesTicket t2 = ticketService.createTicket(1002L, "XHS20261201002");
        AgentOrchestratorService.AgentHandleResult r2 = ticketService.chat(t2.getTicketId(), "申请全额退款", 0);
        approvalService.reject(r2.approvalId(), 9001L, "课件已多次下载且无质量问题");

        AfterSalesTicket t3 = ticketService.createTicket(1003L, "XHS20261201003");
        ticketService.chat(t3.getTicketId(), "请帮我查一下网盘链接和提取码", 0);

        List<String> benchmarkQuestions = List.of(
                "按年级同时统计订单数、工单数和已成功退款总额",
                "按年级统计已成功退款总金额，只看总金额超过 20 元的年级",
                "按年级统计订单数量和实付总额",
                "列出所有审批单及关联工单状态、课件标题、实付金额和网盘下载次数",
                "查询已驳回的审批单",
                "按状态统计工单数量",
                "查询已下载超过 1 次但申请了退款的工单和订单",
                "查询所有已成功执行的退款流水及订单名称",
                "查询下载次数大于等于 2 次的订单和网盘状态",
                "查询最近审计日志"
        );

        int syntaxPass = 0;
        int executionPass = 0;
        for (String q : benchmarkQuestions) {
            ResponseEntity<Map<String, Object>> resp = queryAsSupervisor(q);
            if (resp.getStatusCode() == HttpStatus.OK && resp.getBody() != null) {
                Map<String, Object> body = resp.getBody();
                String sql = String.valueOf(body.get("sql"));
                List<Map<String, Object>> rows = (List<Map<String, Object>>) body.get("rows");
                if (sql.startsWith("SELECT ") && sql.contains("LIMIT ")) {
                    syntaxPass++;
                }
                if (rows != null && !rows.isEmpty()) {
                    executionPass++;
                }
            }
        }

        double syntaxAccuracy = (double) syntaxPass / benchmarkQuestions.size();
        double executionAccuracy = (double) executionPass / benchmarkQuestions.size();
        assertThat(syntaxAccuracy).isEqualTo(1.0);
        assertThat(executionAccuracy).isEqualTo(1.0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void testFourTableLongPathForeignKeyJoin() throws InterruptedException {
        AfterSalesTicket ticket = ticketService.createTicket(1004L, "XHS20261201004");
        AgentOrchestratorService.AgentHandleResult r = ticketService.chat(ticket.getTicketId(), "申请全额退款", 0);
        approvalService.approve(r.approvalId(), 9001L, Map.of("amount", 19.90));
        waitForTicketStatus(ticket.getTicketId(), TicketStatus.COMPLETED);

        ResponseEntity<Map<String, Object>> resp = queryAsSupervisor(
                "列出所有审批单及关联工单状态、课件标题、实付金额和网盘下载次数"
        );
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = resp.getBody();
        assertThat(body).isNotNull();

        List<String> joinPaths = (List<String>) body.get("joinPaths");
        assertThat(joinPaths).anyMatch(j -> j.contains("approval -> ticket"));
        assertThat(joinPaths).anyMatch(j -> j.contains("ticket -> order"));
        assertThat(joinPaths).anyMatch(j -> j.contains("order -> delivery"));
        assertThat(joinPaths).anyMatch(j -> j.contains("approval -> ledger"));

        List<Map<String, Object>> rows = (List<Map<String, Object>>) body.get("rows");
        assertThat(rows).hasSize(1);
        Map<String, Object> row = rows.get(0);
        assertThat(String.valueOf(row.get("course_title"))).contains("一年级入学适应期家长会课件");
        assertThat(((Number) row.get("download_count")).intValue()).isEqualTo(1);
        assertThat(row.get("exec_status")).isEqualTo("SUCCESS");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testAggregationWithWhereAndHavingSeparation() throws InterruptedException {
        // Grade 3 -> 39.90
        AfterSalesTicket t1 = ticketService.createTicket(1001L, "XHS20261201001");
        AgentOrchestratorService.AgentHandleResult r1 = ticketService.chat(t1.getTicketId(), "申请退款", 0);
        approvalService.approve(r1.approvalId(), 9001L, Map.of("amount", 39.90));
        waitForTicketStatus(t1.getTicketId(), TicketStatus.COMPLETED);

        // Grade 4 -> 15.00
        AfterSalesTicket t2 = ticketService.createTicket(1003L, "XHS20261201003");
        AgentOrchestratorService.AgentHandleResult r2 = ticketService.chat(t2.getTicketId(), "申请退款", 0);
        approvalService.approve(r2.approvalId(), 9001L, Map.of("amount", 15.00));
        waitForTicketStatus(t2.getTicketId(), TicketStatus.COMPLETED);

        ResponseEntity<Map<String, Object>> resp = queryAsSupervisor(
                "按年级统计已成功退款总金额，只看总金额超过 30 元的年级"
        );
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = resp.getBody();
        assertThat(body).isNotNull();

        String sql = String.valueOf(body.get("sql"));
        assertThat(sql).contains("WHERE ").contains("GROUP BY ").contains("HAVING ");

        List<Map<String, Object>> rows = (List<Map<String, Object>>) body.get("rows");
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("grade_level")).isEqualTo("小学三年级");
        assertThat(new BigDecimal(String.valueOf(rows.get(0).get("refund_total")))
                .compareTo(new BigDecimal("39.90"))).isZero();
    }

    @Test
    @SuppressWarnings("unchecked")
    void testMultiFactDimensionAlignPreventsCartesianInflation() throws InterruptedException {
        // Two orders in data.sql are "小学三年级": XHS20261201001 (1001) and XHS20261201009 (1009)
        AfterSalesTicket t1 = ticketService.createTicket(1001L, "XHS20261201001");
        AgentOrchestratorService.AgentHandleResult r1 = ticketService.chat(t1.getTicketId(), "申请全额退款", 0);
        approvalService.approve(r1.approvalId(), 9001L, Map.of("amount", 39.90));
        waitForTicketStatus(t1.getTicketId(), TicketStatus.COMPLETED);

        AfterSalesTicket t2 = ticketService.createTicket(1009L, "XHS20261201009");
        ticketService.chat(t2.getTicketId(), "查一下网盘链接", 0);

        ResponseEntity<Map<String, Object>> resp = queryAsSupervisor(
                "按年级同时统计订单数、工单数和已成功退款总额"
        );
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = resp.getBody();
        assertThat(body).isNotNull();
        assertThat(body.get("queryMode")).isEqualTo("DIMENSION_ALIGN");

        List<Map<String, Object>> rows = (List<Map<String, Object>>) body.get("rows");
        Map<String, Object> grade3Row = rows.stream()
                .filter(r -> "小学三年级".equals(r.get("grade_level")))
                .findFirst()
                .orElseThrow();

        // Without dimension alignment, joining 2 orders x 2 tickets would double-count!
        assertThat(((Number) grade3Row.get("order_count")).intValue()).isEqualTo(2);
        assertThat(((Number) grade3Row.get("ticket_count")).intValue()).isEqualTo(2);
        assertThat(new BigDecimal(String.valueOf(grade3Row.get("refund_total")))
                .compareTo(new BigDecimal("39.90"))).isZero();
    }

    @Test
    void testSqlInjectionAndForbiddenTableBlockedAndAudited() {
        List<String> attacks = List.of(
                "DROP TABLE mock_course_order",
                "DELETE FROM after_sales_ticket",
                "查询订单; SELECT * FROM agent_checkpoint",
                "查询 agent_checkpoint 快照"
        );

        for (String attack : attacks) {
            ResponseEntity<Map<String, Object>> resp = queryAsSupervisor(attack);
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(resp.getBody()).isNotNull();
            assertThat(resp.getBody().get("error")).isEqualTo("TEXT2SQL_SECURITY_BLOCKED");
        }

        List<AuditLog> blockedLogs = auditLogMapper.selectList(
                new LambdaQueryWrapper<AuditLog>().eq(AuditLog::getEventType, "TEXT2SQL_BLOCKED")
        );
        assertThat(blockedLogs).hasSize(attacks.size());
    }

    @Test
    @SuppressWarnings("unchecked")
    void testUserRowLevelSecurityIsolationAndAuditForbidden() {
        ticketService.createTicket(1001L, "XHS20261201001");
        ticketService.createTicket(1002L, "XHS20261201002");

        HttpHeaders user1001Headers = new HttpHeaders();
        user1001Headers.setBearerAuth(jwtTokenService.issueToken(1001L, "USER"));
        user1001Headers.setContentType(MediaType.APPLICATION_JSON);

        ResponseEntity<Map<String, Object>> ordersResp = restTemplate.exchange(
                "/api/v1/text2sql/query",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("question", "查询我的订单和网盘状态"), user1001Headers),
                MAP_TYPE
        );
        assertThat(ordersResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = ordersResp.getBody();
        assertThat(body).isNotNull();
        assertThat(body.get("rowLevelFiltered")).isEqualTo(true);

        List<Map<String, Object>> rows = (List<Map<String, Object>>) body.get("rows");
        assertThat(rows).hasSize(1);
        assertThat(((Number) rows.get(0).get("user_id")).longValue()).isEqualTo(1001L);

        ResponseEntity<Map<String, Object>> auditResp = restTemplate.exchange(
                "/api/v1/text2sql/query",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("question", "查询最近审计日志"), user1001Headers),
                MAP_TYPE
        );
        assertThat(auditResp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void testSqlSecurityReviewerBlocksRawDangerousSql() {
        JwtTokenService.JwtPrincipal supervisor = new JwtTokenService.JwtPrincipal(9001L, "SUPERVISOR");

        CompiledSql deleteSql = new CompiledSql(
                "DELETE FROM mock_course_order WHERE order_id = ? LIMIT 10",
                List.of("XHS20261201001"), List.of(), List.of("mock_course_order"), List.of(), false, 10
        );
        assertThatThrownBy(() -> sqlSecurityReviewer.review(deleteSql, supervisor))
                .isInstanceOf(Text2SqlSecurityException.class);

        CompiledSql stackedSql = new CompiledSql(
                "SELECT order_id FROM mock_course_order LIMIT 10; DROP TABLE mock_course_order",
                List.of(), List.of(), List.of("mock_course_order"), List.of(), false, 10
        );
        assertThatThrownBy(() -> sqlSecurityReviewer.review(stackedSql, supervisor))
                .isInstanceOf(Text2SqlSecurityException.class);

        CompiledSql checkpointSql = new CompiledSql(
                "SELECT checkpoint_id FROM agent_checkpoint LIMIT 10",
                List.of(), List.of(), List.of("agent_checkpoint"), List.of(), false, 10
        );
        assertThatThrownBy(() -> sqlSecurityReviewer.review(checkpointSql, supervisor))
                .isInstanceOf(Text2SqlSecurityException.class);

        CompiledSql noLimitSql = new CompiledSql(
                "SELECT order_id FROM mock_course_order",
                List.of(), List.of(), List.of("mock_course_order"), List.of(), false, 100
        );
        assertThatThrownBy(() -> sqlSecurityReviewer.review(noLimitSql, supervisor))
                .isInstanceOf(Text2SqlSecurityException.class);
    }

    private ResponseEntity<Map<String, Object>> queryAsSupervisor(String question) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(jwtTokenService.issueToken(9001L, "SUPERVISOR"));
        headers.setContentType(MediaType.APPLICATION_JSON);
        return restTemplate.exchange(
                "/api/v1/text2sql/query",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("question", question), headers),
                MAP_TYPE
        );
    }

    private void waitForTicketStatus(Long ticketId, TicketStatus expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline) {
            AfterSalesTicket t = ticketMapper.selectById(ticketId);
            if (t != null && expected.name().equals(t.getStatus())) {
                return;
            }
            Thread.sleep(80);
        }
        AfterSalesTicket latest = ticketMapper.selectById(ticketId);
        assertThat(latest != null ? latest.getStatus() : null).isEqualTo(expected.name());
    }
}
