package com.xhs.aftersales.controller;

import com.xhs.aftersales.agent.AgentOrchestratorService;
import com.xhs.aftersales.domain.entity.AfterSalesTicket;
import com.xhs.aftersales.security.JwtTokenService;
import com.xhs.aftersales.service.SseHubService;
import com.xhs.aftersales.service.TicketService;
import com.xhs.aftersales.web.JwtAuthInterceptor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

@RestController
@RequestMapping("/api/v1/tickets")
public class TicketController {

    private final TicketService ticketService;
    private final SseHubService sseHub;

    public TicketController(TicketService ticketService, SseHubService sseHub) {
        this.ticketService = ticketService;
        this.sseHub = sseHub;
    }

    public record CreateTicketRequest(Long userId, @NotBlank(message = "orderId 不能为空") String orderId) {}

    public record ChatMessageRequest(@NotBlank(message = "message 不能为空") String message, Long expireSeconds) {}

    @GetMapping
    public List<AfterSalesTicket> listTickets(
            @RequestParam(required = false) String orderId,
            @RequestAttribute(name = JwtAuthInterceptor.AUTH_PRINCIPAL_ATTR, required = false) JwtTokenService.JwtPrincipal principal) {
        return ticketService.listTicketsForPrincipal(principal, orderId);
    }

    @PostMapping
    public AfterSalesTicket createTicket(
            @Valid @RequestBody CreateTicketRequest request,
            @RequestAttribute(name = JwtAuthInterceptor.AUTH_PRINCIPAL_ATTR, required = false) JwtTokenService.JwtPrincipal principal) {
        ticketService.assertCreateOwnership(request.userId(), request.orderId(), principal);
        Long effectiveUserId = request.userId() != null ? request.userId()
                : (principal != null ? principal.userId() : null);
        return ticketService.createTicket(effectiveUserId, request.orderId());
    }

    @GetMapping("/{ticketId}")
    public Map<String, Object> getTicket(
            @PathVariable Long ticketId,
            @RequestAttribute(name = JwtAuthInterceptor.AUTH_PRINCIPAL_ATTR, required = false) JwtTokenService.JwtPrincipal principal) {
        ticketService.assertTicketOwnership(ticketId, principal);
        return ticketService.getTicketDetail(ticketId);
    }

    @GetMapping("/{ticketId}/context-metrics")
    public Map<String, Object> getContextMetrics(
            @PathVariable Long ticketId,
            @RequestAttribute(name = JwtAuthInterceptor.AUTH_PRINCIPAL_ATTR, required = false) JwtTokenService.JwtPrincipal principal) {
        ticketService.assertTicketOwnership(ticketId, principal);
        return ticketService.getContextMetrics(ticketId);
    }

    @PostMapping("/{ticketId}/chat")
    public AgentOrchestratorService.AgentHandleResult chatSync(
            @PathVariable Long ticketId,
            @Valid @RequestBody ChatMessageRequest request,
            @RequestAttribute(name = JwtAuthInterceptor.AUTH_PRINCIPAL_ATTR, required = false) JwtTokenService.JwtPrincipal principal) {
        ticketService.assertTicketOwnership(ticketId, principal);
        long expireSec = request.expireSeconds() != null ? request.expireSeconds() : 0L;
        return ticketService.chat(ticketId, request.message(), expireSec);
    }

    @GetMapping(value = "/{ticketId}/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStream(
            @PathVariable Long ticketId,
            @RequestParam(required = false) String message,
            @RequestParam(required = false, defaultValue = "0") long expireSeconds,
            @RequestAttribute(name = JwtAuthInterceptor.AUTH_PRINCIPAL_ATTR, required = false) JwtTokenService.JwtPrincipal principal) {
        ticketService.assertTicketOwnership(ticketId, principal);
        SseEmitter emitter = sseHub.register(ticketId);
        if (message != null && !message.isBlank()) {
            CompletableFuture.runAsync(() -> ticketService.chat(ticketId, message, expireSeconds));
        } else {
            sseHub.pushStep(ticketId, "SUBSCRIBED", "已建立 SSE 实时监听通道，等待审批状态变更...");
        }
        return emitter;
    }
}
