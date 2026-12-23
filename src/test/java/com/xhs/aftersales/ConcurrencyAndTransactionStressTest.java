package com.xhs.aftersales;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.xhs.aftersales.agent.AgentOrchestratorService;
import com.xhs.aftersales.domain.entity.AfterSalesTicket;
import com.xhs.aftersales.domain.entity.ApprovalTask;
import com.xhs.aftersales.domain.entity.ExecutionLedger;
import com.xhs.aftersales.domain.enums.ActionType;
import com.xhs.aftersales.domain.enums.ApprovalStatus;
import com.xhs.aftersales.domain.enums.ExecStatus;
import com.xhs.aftersales.domain.enums.TicketStatus;
import com.xhs.aftersales.infra.lock.LocalDistributedLockAdapter;
import com.xhs.aftersales.mapper.AfterSalesTicketMapper;
import com.xhs.aftersales.mapper.AgentCheckpointMapper;
import com.xhs.aftersales.mapper.ApprovalTaskMapper;
import com.xhs.aftersales.mapper.AuditLogMapper;
import com.xhs.aftersales.mapper.ExecutionLedgerMapper;
import com.xhs.aftersales.security.JwtTokenService;
import com.xhs.aftersales.service.MockPaymentService;
import com.xhs.aftersales.service.SseHubService;
import com.xhs.aftersales.service.TicketService;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ConcurrencyAndTransactionStressTest {

    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE =
            new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<List<Map<String, Object>>> LIST_MAP_TYPE =
            new ParameterizedTypeReference<>() {};

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private DataSource dataSource;
    @Autowired
    private TicketService ticketService;
    @Autowired
    private JwtTokenService jwtTokenService;
    @Autowired
    private MockPaymentService mockPaymentService;
    @Autowired
    private SseHubService sseHubService;
    @Autowired
    private LocalDistributedLockAdapter localLockAdapter;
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
    void testConcurrentTicketCreation64ThreadsZeroDuplicates() throws Exception {
        int threads = 64;
        String userToken = jwtTokenService.issueToken(1001L, "USER");
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch doneGate = new CountDownLatch(threads);
        AtomicInteger okCount = new AtomicInteger();
        AtomicInteger conflictCount = new AtomicInteger();
        AtomicInteger serverErrorCount = new AtomicInteger();
        Set<Long> returnedTicketIds = ConcurrentHashMap.newKeySet();

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    try {
                        startGate.await();
                        HttpHeaders headers = bearerJsonHeaders(userToken);
                        ResponseEntity<Map<String, Object>> resp = restTemplate.exchange(
                                "/api/v1/tickets",
                                HttpMethod.POST,
                                new HttpEntity<>(Map.of("userId", 1001L, "orderId", "XHS20261201001"), headers),
                                MAP_TYPE
                        );
                        if (resp.getStatusCode() == HttpStatus.OK && resp.getBody() != null) {
                            okCount.incrementAndGet();
                            returnedTicketIds.add(((Number) resp.getBody().get("ticketId")).longValue());
                        } else if (resp.getStatusCode() == HttpStatus.CONFLICT) {
                            conflictCount.incrementAndGet();
                        } else if (resp.getStatusCode().is5xxServerError()) {
                            serverErrorCount.incrementAndGet();
                        }
                    } catch (Exception e) {
                        serverErrorCount.incrementAndGet();
                    } finally {
                        doneGate.countDown();
                    }
                });
            }
            startGate.countDown();
            assertThat(doneGate.await(20, TimeUnit.SECONDS)).isTrue();
        }

        List<AfterSalesTicket> rows = ticketMapper.selectList(
                new LambdaQueryWrapper<AfterSalesTicket>().eq(AfterSalesTicket::getOrderId, "XHS20261201001")
        );
        System.out.printf("[STRESS-LOCAL] ConcurrentTicketCreate(64): ok=%d, conflict=%d, 5xx=%d, dbRows=%d%n",
                okCount.get(), conflictCount.get(), serverErrorCount.get(), rows.size());

        assertThat(serverErrorCount.get()).isZero();
        assertThat(okCount.get()).isGreaterThanOrEqualTo(1);
        assertThat(okCount.get() + conflictCount.get()).isEqualTo(threads);
        assertThat(returnedTicketIds).hasSize(1);
        assertThat(rows).hasSize(1);
    }

    @Test
    void testMixedApproveAndRejectRace100ThreadsStrictMutualExclusion() throws Exception {
        AfterSalesTicket ticket = ticketService.createTicket(1002L, "XHS20261201002");
        AgentOrchestratorService.AgentHandleResult chat = ticketService.chat(ticket.getTicketId(), "申请全额退款", 0);
        Long approvalId = chat.approvalId();
        String supervisorToken = jwtTokenService.issueToken(9001L, "SUPERVISOR");

        int total = 100;
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch doneGate = new CountDownLatch(total);
        AtomicInteger approveOk = new AtomicInteger();
        AtomicInteger rejectOk = new AtomicInteger();
        AtomicInteger rejectedAsConflict = new AtomicInteger();
        AtomicInteger serverErrors = new AtomicInteger();

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < total; i++) {
                boolean isApprove = (i % 2 == 0);
                pool.submit(() -> {
                    try {
                        startGate.await();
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
                                        new HttpEntity<>(Map.of("approverId", 9001L, "rejectReason", "并发竞态驳回"), headers),
                                        MAP_TYPE);

                        if (resp.getStatusCode() == HttpStatus.OK) {
                            if (isApprove) approveOk.incrementAndGet();
                            else rejectOk.incrementAndGet();
                        } else if (resp.getStatusCode() == HttpStatus.CONFLICT) {
                            rejectedAsConflict.incrementAndGet();
                        } else if (resp.getStatusCode().is5xxServerError()) {
                            serverErrors.incrementAndGet();
                        }
                    } catch (Exception e) {
                        serverErrors.incrementAndGet();
                    } finally {
                        doneGate.countDown();
                    }
                });
            }
            startGate.countDown();
            assertThat(doneGate.await(25, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(serverErrors.get()).isZero();
        assertThat(approveOk.get() + rejectOk.get()).isEqualTo(1);
        assertThat(rejectedAsConflict.get()).isEqualTo(total - 1);

        List<ExecutionLedger> ledgers = ledgerMapper.selectList(
                new LambdaQueryWrapper<ExecutionLedger>().eq(ExecutionLedger::getApprovalId, approvalId)
        );
        if (approveOk.get() == 1) {
            waitForTicketStatus(ticket.getTicketId(), TicketStatus.COMPLETED);
            assertThat(ledgers).hasSize(1);
            assertThat(mockPaymentService.getActualSettlementCount()).isEqualTo(1);
        } else {
            AfterSalesTicket latest = ticketMapper.selectById(ticket.getTicketId());
            assertThat(latest.getStatus()).isEqualTo(TicketStatus.REJECTED.name());
            assertThat(ledgers).isEmpty();
            assertThat(mockPaymentService.getActualSettlementCount()).isZero();
        }
        System.out.printf("[STRESS-LOCAL] MixedApproveRejectRace(100): approveOk=%d, rejectOk=%d, conflicts=%d, 5xx=%d%n",
                approveOk.get(), rejectOk.get(), rejectedAsConflict.get(), serverErrors.get());
    }

    @Test
    void testInvalidOverrideRollbackAndLockReleaseNoDeadlock() throws Exception {
        AfterSalesTicket ticket = ticketService.createTicket(1001L, "XHS20261201001");
        AgentOrchestratorService.AgentHandleResult chat = ticketService.chat(ticket.getTicketId(), "未下载课件申请全额退款", 0);
        Long approvalId = chat.approvalId();
        HttpHeaders supervisorHeaders = bearerJsonHeaders(jwtTokenService.issueToken(9001L, "SUPERVISOR"));

        // 1. Over-limit override fails -> tx rolls back and lock must be released
        ResponseEntity<Map<String, Object>> badResp = restTemplate.exchange(
                "/api/v1/approvals/" + approvalId + "/approve",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("approverId", 9001L, "overrideParams", Map.of("amount", 999.00)), supervisorHeaders),
                MAP_TYPE
        );
        assertThat(badResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(approvalMapper.selectById(approvalId).getStatus()).isEqualTo(ApprovalStatus.PENDING.name());
        assertThat(ticketMapper.selectById(ticket.getTicketId()).getStatus()).isEqualTo(TicketStatus.PENDING_APPROVAL.name());
        assertThat(ledgerMapper.selectList(
                new LambdaQueryWrapper<ExecutionLedger>().eq(ExecutionLedger::getApprovalId, approvalId))).isEmpty();
        assertThat(mockPaymentService.getActualSettlementCount()).isZero();

        // 2. Immediate valid retry succeeds without deadlock
        ResponseEntity<Map<String, Object>> okResp = restTemplate.exchange(
                "/api/v1/approvals/" + approvalId + "/approve",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("approverId", 9001L, "overrideParams", Map.of("amount", 19.90)), supervisorHeaders),
                MAP_TYPE
        );
        assertThat(okResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        waitForTicketStatus(ticket.getTicketId(), TicketStatus.COMPLETED);

        ExecutionLedger ledger = ledgerMapper.selectOne(
                new LambdaQueryWrapper<ExecutionLedger>().eq(ExecutionLedger::getApprovalId, approvalId)
        );
        assertThat(ledger).isNotNull();
        assertThat(ledger.getAmount()).isEqualByComparingTo("19.90");
        assertThat(mockPaymentService.getActualSettlementCount()).isEqualTo(1);
    }

    @Test
    void testDirectDatabaseDefensesOptimisticLockAndUniqueIndex() throws Exception {
        // Seed a ticket + pending approval directly to bypass distributed lock
        AfterSalesTicket ticket = ticketService.createTicket(1001L, "XHS20261201001");
        AgentOrchestratorService.AgentHandleResult chat = ticketService.chat(ticket.getTicketId(), "申请全额退款", 0);
        Long approvalId = chat.approvalId();
        ApprovalTask baseTask = approvalMapper.selectById(approvalId);
        assertThat(baseTask.getVersion()).isEqualTo(0);

        int threads = 32;
        CountDownLatch optStart = new CountDownLatch(1);
        CountDownLatch optDone = new CountDownLatch(threads);
        AtomicInteger optWon = new AtomicInteger();
        AtomicInteger optLost = new AtomicInteger();
        AtomicInteger optUnexpected = new AtomicInteger();

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < threads; i++) {
                ApprovalTask copy = copyTask(baseTask);
                copy.setStatus(ApprovalStatus.APPROVED.name());
                copy.setApproverId(9001L + i);
                copy.setUpdatedAt(LocalDateTime.now());
                pool.submit(() -> {
                    try {
                        optStart.await();
                        int affected = approvalMapper.updateById(copy);
                        if (affected == 1) optWon.incrementAndGet();
                        else optLost.incrementAndGet();
                    } catch (Exception e) {
                        optUnexpected.incrementAndGet();
                    } finally {
                        optDone.countDown();
                    }
                });
            }
            optStart.countDown();
            assertThat(optDone.await(15, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(optUnexpected.get()).isZero();
        assertThat(optWon.get()).isEqualTo(1);
        assertThat(optLost.get()).isEqualTo(threads - 1);

        // Unique idempotency_key defense under 32 concurrent inserts
        String dupKey = "REFUND:88888";
        CountDownLatch uqStart = new CountDownLatch(1);
        CountDownLatch uqDone = new CountDownLatch(threads);
        AtomicInteger uqWon = new AtomicInteger();
        AtomicInteger uqBlocked = new AtomicInteger();
        AtomicInteger uqUnexpected = new AtomicInteger();

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < threads; i++) {
                ExecutionLedger ledger = new ExecutionLedger();
                ledger.setIdempotencyKey(dupKey);
                ledger.setTicketId(ticket.getTicketId());
                ledger.setApprovalId(approvalId);
                ledger.setActionType(ActionType.REFUND.name());
                ledger.setAmount(new BigDecimal("19.90"));
                ledger.setExecStatus(ExecStatus.INIT.name());
                ledger.setRetryCount(0);
                ledger.setCreatedAt(LocalDateTime.now());
                ledger.setUpdatedAt(LocalDateTime.now());
                pool.submit(() -> {
                    try {
                        uqStart.await();
                        ledgerMapper.insert(ledger);
                        uqWon.incrementAndGet();
                    } catch (DataAccessException e) {
                        uqBlocked.incrementAndGet();
                    } catch (Exception e) {
                        uqUnexpected.incrementAndGet();
                    } finally {
                        uqDone.countDown();
                    }
                });
            }
            uqStart.countDown();
            assertThat(uqDone.await(15, TimeUnit.SECONDS)).isTrue();
        }

        List<ExecutionLedger> inserted = ledgerMapper.selectList(
                new LambdaQueryWrapper<ExecutionLedger>().eq(ExecutionLedger::getIdempotencyKey, dupKey)
        );
        System.out.printf("[STRESS-LOCAL] DirectDBDefenses(32): optWon=%d/optLost=%d, uqWon=%d/uqBlocked=%d%n",
                optWon.get(), optLost.get(), uqWon.get(), uqBlocked.get());

        assertThat(uqUnexpected.get()).isZero();
        assertThat(uqWon.get()).isEqualTo(1);
        assertThat(uqBlocked.get()).isEqualTo(threads - 1);
        assertThat(inserted).hasSize(1);
    }

    @Test
    void testVirtualThreadHighConcurrencyReadsAndHikariNoLeak() throws Exception {
        AfterSalesTicket t1 = ticketService.createTicket(1001L, "XHS20261201001");
        AfterSalesTicket t2 = ticketService.createTicket(1002L, "XHS20261201002");
        String user1001Token = jwtTokenService.issueToken(1001L, "USER");
        String user1002Token = jwtTokenService.issueToken(1002L, "USER");
        String supervisorToken = jwtTokenService.issueToken(9001L, "SUPERVISOR");

        int totalRequests = 120;
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch doneGate = new CountDownLatch(totalRequests);
        AtomicInteger okCount = new AtomicInteger();
        AtomicInteger failCount = new AtomicInteger();
        List<Long> latenciesMs = Collections.synchronizedList(new ArrayList<>(totalRequests));

        long wallStartNs = System.nanoTime();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < totalRequests; i++) {
                int mod = i % 3;
                pool.submit(() -> {
                    long reqStartNs = 0L;
                    try {
                        startGate.await();
                        reqStartNs = System.nanoTime();
                        if (mod == 0) {
                            ResponseEntity<List<Map<String, Object>>> r = restTemplate.exchange(
                                    "/api/v1/tickets",
                                    HttpMethod.GET,
                                    new HttpEntity<>(bearerJsonHeaders(user1001Token)),
                                    LIST_MAP_TYPE
                            );
                            boolean isolated = r.getStatusCode() == HttpStatus.OK
                                    && r.getBody() != null
                                    && r.getBody().stream().allMatch(m -> ((Number) m.get("ticketId")).longValue() == t1.getTicketId());
                            if (isolated) okCount.incrementAndGet();
                            else failCount.incrementAndGet();
                        } else if (mod == 1) {
                            ResponseEntity<List<Map<String, Object>>> r = restTemplate.exchange(
                                    "/api/v1/tickets",
                                    HttpMethod.GET,
                                    new HttpEntity<>(bearerJsonHeaders(user1002Token)),
                                    LIST_MAP_TYPE
                            );
                            boolean isolated = r.getStatusCode() == HttpStatus.OK
                                    && r.getBody() != null
                                    && r.getBody().stream().allMatch(m -> ((Number) m.get("ticketId")).longValue() == t2.getTicketId());
                            if (isolated) okCount.incrementAndGet();
                            else failCount.incrementAndGet();
                        } else {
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
        long p50 = percentile(sorted, 0.50);
        long p95 = percentile(sorted, 0.95);
        long p99 = percentile(sorted, 0.99);

        // Give Hikari brief window to return connections from Tomcat worker threads
        Thread.sleep(150);
        int activeConns = -1;
        if (dataSource instanceof HikariDataSource hikari && hikari.getHikariPoolMXBean() != null) {
            activeConns = hikari.getHikariPoolMXBean().getActiveConnections();
        }

        System.out.printf("[STRESS-LOCAL] MixedReads+Text2SQL(120 VT): ok=%d, fail=%d, totalMs=%d, TPS=%.1f, P50=%dms, P95=%dms, P99=%dms, hikariActive=%d%n",
                okCount.get(), failCount.get(), totalMs, tps, p50, p95, p99, activeConns);

        assertThat(failCount.get()).isZero();
        assertThat(okCount.get()).isEqualTo(totalRequests);
        if (activeConns >= 0) {
            assertThat(activeConns).isZero();
        }
    }

    private ApprovalTask copyTask(ApprovalTask src) {
        ApprovalTask c = new ApprovalTask();
        c.setApprovalId(src.getApprovalId());
        c.setTicketId(src.getTicketId());
        c.setCheckpointId(src.getCheckpointId());
        c.setActionType(src.getActionType());
        c.setProposedParamsJson(src.getProposedParamsJson());
        c.setFinalParamsJson(src.getFinalParamsJson());
        c.setEvidenceSummary(src.getEvidenceSummary());
        c.setStatus(src.getStatus());
        c.setApproverId(src.getApproverId());
        c.setRejectReason(src.getRejectReason());
        c.setExpireTime(src.getExpireTime());
        c.setVersion(src.getVersion());
        c.setCreatedAt(src.getCreatedAt());
        c.setUpdatedAt(src.getUpdatedAt());
        return c;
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
