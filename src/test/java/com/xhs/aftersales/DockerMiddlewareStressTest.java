package com.xhs.aftersales;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.xhs.aftersales.agent.AgentOrchestratorService;
import com.xhs.aftersales.domain.entity.AfterSalesTicket;
import com.xhs.aftersales.domain.entity.ExecutionLedger;
import com.xhs.aftersales.domain.enums.ApprovalStatus;
import com.xhs.aftersales.domain.enums.TicketStatus;
import com.xhs.aftersales.infra.lock.DistributedLockPort;
import com.xhs.aftersales.infra.lock.RedissonDistributedLockAdapter;
import com.xhs.aftersales.infra.mq.AsyncTaskQueuePort;
import com.xhs.aftersales.infra.mq.RabbitMqTaskQueueAdapter;
import com.xhs.aftersales.mapper.AfterSalesTicketMapper;
import com.xhs.aftersales.mapper.AgentCheckpointMapper;
import com.xhs.aftersales.mapper.ApprovalTaskMapper;
import com.xhs.aftersales.mapper.AuditLogMapper;
import com.xhs.aftersales.mapper.ExecutionLedgerMapper;
import com.xhs.aftersales.security.JwtTokenService;
import com.xhs.aftersales.service.MockPaymentService;
import com.xhs.aftersales.service.TicketService;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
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
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "RUN_DOCKER_IT", matches = "true")
@ActiveProfiles("docker")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DockerMiddlewareStressTest {

    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE =
            new ParameterizedTypeReference<>() {};

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private DataSource dataSource;
    @Autowired
    private DistributedLockPort distributedLockPort;
    @Autowired
    private AsyncTaskQueuePort asyncTaskQueuePort;
    @Autowired
    private TicketService ticketService;
    @Autowired
    private JwtTokenService jwtTokenService;
    @Autowired
    private MockPaymentService mockPaymentService;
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
    }

    @Test
    void testRealMiddlewareBeansActive() throws Exception {
        assertThat(distributedLockPort).isInstanceOf(RedissonDistributedLockAdapter.class);
        assertThat(asyncTaskQueuePort).isInstanceOf(RabbitMqTaskQueueAdapter.class);
        try (Connection conn = dataSource.getConnection()) {
            assertThat(conn.getMetaData().getURL()).contains("jdbc:mysql:");
        }
    }

    @Test
    void testRealDockerMixedApproveRejectRace60Threads() throws Exception {
        AfterSalesTicket ticket = ticketService.createTicket(1002L, "XHS20261201002");
        AgentOrchestratorService.AgentHandleResult chat = ticketService.chat(ticket.getTicketId(), "申请全额退款", 0);
        Long approvalId = chat.approvalId();
        String supervisorToken = jwtTokenService.issueToken(9001L, "SUPERVISOR");

        int total = 60;
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch doneGate = new CountDownLatch(total);
        AtomicInteger approveOk = new AtomicInteger();
        AtomicInteger rejectOk = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        AtomicInteger serverErrors = new AtomicInteger();
        List<Long> latenciesMs = Collections.synchronizedList(new ArrayList<>(total));

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < total; i++) {
                boolean isApprove = (i % 2 == 0);
                pool.submit(() -> {
                    long reqStartNs = 0L;
                    try {
                        startGate.await();
                        reqStartNs = System.nanoTime();
                        HttpHeaders headers = bearerJsonHeaders(supervisorToken);
                        ResponseEntity<Map<String, Object>> resp = isApprove
                                ? restTemplate.exchange(
                                        "/api/v1/approvals/" + approvalId + "/approve",
                                        HttpMethod.POST,
                                        new HttpEntity<>(Map.of("approverId", 9001L), headers),
                                        MAP_TYPE)
                                : restTemplate.exchange(
                                        "/api/v1/approvals/" + approvalId + "/reject",
                                        HttpMethod.POST,
                                        new HttpEntity<>(Map.of("approverId", 9001L, "rejectReason", "Docker 真中间件竞态驳回"), headers),
                                        MAP_TYPE);

                        if (resp.getStatusCode() == HttpStatus.OK) {
                            if (isApprove) approveOk.incrementAndGet();
                            else rejectOk.incrementAndGet();
                        } else if (resp.getStatusCode() == HttpStatus.CONFLICT) {
                            conflicts.incrementAndGet();
                        } else if (resp.getStatusCode().is5xxServerError()) {
                            serverErrors.incrementAndGet();
                        }
                    } catch (Exception e) {
                        serverErrors.incrementAndGet();
                    } finally {
                        if (reqStartNs > 0L) {
                            latenciesMs.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - reqStartNs));
                        }
                        doneGate.countDown();
                    }
                });
            }
            startGate.countDown();
            assertThat(doneGate.await(30, TimeUnit.SECONDS)).isTrue();
        }

        List<Long> sorted = new ArrayList<>(latenciesMs);
        Collections.sort(sorted);
        System.out.printf("[STRESS-DOCKER] Redisson+MySQL+RabbitMQ Race(60): approveOk=%d, rejectOk=%d, conflicts=%d, 5xx=%d, P50=%dms, P95=%dms, P99=%dms%n",
                approveOk.get(), rejectOk.get(), conflicts.get(), serverErrors.get(),
                percentile(sorted, 0.50), percentile(sorted, 0.95), percentile(sorted, 0.99));

        assertThat(serverErrors.get()).isZero();
        assertThat(approveOk.get() + rejectOk.get()).isEqualTo(1);
        assertThat(conflicts.get()).isEqualTo(total - 1);

        List<ExecutionLedger> ledgers = ledgerMapper.selectList(
                new LambdaQueryWrapper<ExecutionLedger>().eq(ExecutionLedger::getApprovalId, approvalId)
        );
        if (approveOk.get() == 1) {
            waitForTicketStatus(ticket.getTicketId(), TicketStatus.COMPLETED);
            List<ExecutionLedger> completedLedgers = ledgerMapper.selectList(
                    new LambdaQueryWrapper<ExecutionLedger>().eq(ExecutionLedger::getApprovalId, approvalId)
            );
            assertThat(completedLedgers).hasSize(1);
            assertThat(completedLedgers.get(0).getExecStatus()).isEqualTo("SUCCESS");
            assertThat(completedLedgers.get(0).getExternalTxNo()).isNotBlank();
        } else {
            assertThat(ticketMapper.selectById(ticket.getTicketId()).getStatus()).isEqualTo(TicketStatus.REJECTED.name());
            assertThat(ledgers).isEmpty();
        }
    }

    @Test
    void testRealDockerRollbackAndLockReleaseThenApprove() throws Exception {
        AfterSalesTicket ticket = ticketService.createTicket(1001L, "XHS20261201001");
        AgentOrchestratorService.AgentHandleResult chat = ticketService.chat(ticket.getTicketId(), "未下载申请全额退款", 0);
        Long approvalId = chat.approvalId();
        HttpHeaders supervisorHeaders = bearerJsonHeaders(jwtTokenService.issueToken(9001L, "SUPERVISOR"));

        ResponseEntity<Map<String, Object>> badResp = restTemplate.exchange(
                "/api/v1/approvals/" + approvalId + "/approve",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("approverId", 9001L, "overrideParams", Map.of("amount", 999.00)), supervisorHeaders),
                MAP_TYPE
        );
        assertThat(badResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(approvalMapper.selectById(approvalId).getStatus()).isEqualTo(ApprovalStatus.PENDING.name());
        assertThat(mockPaymentService.getActualSettlementCount()).isZero();

        ResponseEntity<Map<String, Object>> okResp = restTemplate.exchange(
                "/api/v1/approvals/" + approvalId + "/approve",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("approverId", 9001L, "overrideParams", Map.of("amount", 19.90)), supervisorHeaders),
                MAP_TYPE
        );
        assertThat(okResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        waitForTicketStatus(ticket.getTicketId(), TicketStatus.COMPLETED);
        List<ExecutionLedger> completedLedgers = ledgerMapper.selectList(
                new LambdaQueryWrapper<ExecutionLedger>().eq(ExecutionLedger::getApprovalId, approvalId)
        );
        assertThat(completedLedgers).hasSize(1);
        assertThat(completedLedgers.get(0).getExecStatus()).isEqualTo("SUCCESS");
        assertThat(completedLedgers.get(0).getExternalTxNo()).isNotBlank();
        assertThat(completedLedgers.get(0).getAmount()).isEqualByComparingTo("19.90");
    }

    @Test
    void testRealDockerMySql8ConcurrentText2Sql100Requests() throws Exception {
        String supervisorToken = jwtTokenService.issueToken(9001L, "SUPERVISOR");
        int totalRequests = 100;
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch doneGate = new CountDownLatch(totalRequests);
        AtomicInteger okCount = new AtomicInteger();
        AtomicInteger failCount = new AtomicInteger();
        List<Long> latenciesMs = Collections.synchronizedList(new ArrayList<>(totalRequests));

        long wallStartNs = System.nanoTime();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < totalRequests; i++) {
                pool.submit(() -> {
                    long reqStartNs = 0L;
                    try {
                        startGate.await();
                        reqStartNs = System.nanoTime();
                        ResponseEntity<Map<String, Object>> r = restTemplate.exchange(
                                "/api/v1/text2sql/query",
                                HttpMethod.POST,
                                new HttpEntity<>(
                                        Map.of("question", "按年级同时统计订单数、工单数和已成功退款总额"),
                                        bearerJsonHeaders(supervisorToken)
                                ),
                                MAP_TYPE
                        );
                        if (r.getStatusCode() == HttpStatus.OK && r.getBody() != null
                                && "DIMENSION_ALIGN".equals(r.getBody().get("queryMode"))) {
                            okCount.incrementAndGet();
                        } else {
                            failCount.incrementAndGet();
                        }
                    } catch (Exception e) {
                        failCount.incrementAndGet();
                    } finally {
                        if (reqStartNs > 0L) {
                            latenciesMs.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - reqStartNs));
                        }
                        doneGate.countDown();
                    }
                });
            }
            startGate.countDown();
            assertThat(doneGate.await(30, TimeUnit.SECONDS)).isTrue();
        }
        long totalMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - wallStartNs));
        double tps = (totalRequests * 1000.0) / totalMs;
        List<Long> sorted = new ArrayList<>(latenciesMs);
        Collections.sort(sorted);

        Thread.sleep(150);
        int activeConns = -1;
        if (dataSource instanceof HikariDataSource hikari && hikari.getHikariPoolMXBean() != null) {
            activeConns = hikari.getHikariPoolMXBean().getActiveConnections();
        }

        System.out.printf("[STRESS-DOCKER] MySQL8 Text2SQL(100 VT): ok=%d, fail=%d, totalMs=%d, TPS=%.1f, P50=%dms, P95=%dms, P99=%dms, hikariActive=%d%n",
                okCount.get(), failCount.get(), totalMs, tps,
                percentile(sorted, 0.50), percentile(sorted, 0.95), percentile(sorted, 0.99), activeConns);

        assertThat(failCount.get()).isZero();
        assertThat(okCount.get()).isEqualTo(totalRequests);
        if (activeConns >= 0) {
            assertThat(activeConns).isZero();
        }
    }

    private HttpHeaders bearerJsonHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private long percentile(List<Long> sorted, double q) {
        if (sorted.isEmpty()) return 0L;
        int idx = (int) Math.ceil(q * sorted.size()) - 1;
        idx = Math.max(0, Math.min(idx, sorted.size() - 1));
        return sorted.get(idx);
    }

    private void waitForTicketStatus(Long ticketId, TicketStatus expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000L;
        while (System.currentTimeMillis() < deadline) {
            AfterSalesTicket t = ticketMapper.selectById(ticketId);
            if (t != null && expected.name().equals(t.getStatus())) {
                return;
            }
            Thread.sleep(100);
        }
        AfterSalesTicket latest = ticketMapper.selectById(ticketId);
        assertThat(latest != null ? latest.getStatus() : null).isEqualTo(expected.name());
    }
}
