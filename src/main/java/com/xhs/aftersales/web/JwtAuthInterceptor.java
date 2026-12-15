package com.xhs.aftersales.web;

import com.xhs.aftersales.config.AfterSalesProperties;
import com.xhs.aftersales.security.ForbiddenException;
import com.xhs.aftersales.security.JwtTokenService;
import com.xhs.aftersales.security.UnauthorizedException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class JwtAuthInterceptor implements HandlerInterceptor {

    public static final String AUTH_PRINCIPAL_ATTR = "authPrincipal";

    private final JwtTokenService jwtTokenService;
    private final AfterSalesProperties properties;

    public JwtAuthInterceptor(JwtTokenService jwtTokenService, AfterSalesProperties properties) {
        this.jwtTokenService = jwtTokenService;
        this.properties = properties;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!properties.getSecurity().isJwtEnabled()) {
            return true;
        }
        String token = extractToken(request);
        JwtTokenService.JwtPrincipal principal = jwtTokenService.parseAndVerify(token);
        String uri = request.getRequestURI();
        if (uri.startsWith("/api/v1/approvals") && !"SUPERVISOR".equals(principal.role())) {
            throw new ForbiddenException("权限不足：审批工作台接口仅限 SUPERVISOR 角色访问");
        }
        request.setAttribute(AUTH_PRINCIPAL_ATTR, principal);
        return true;
    }

    private String extractToken(HttpServletRequest request) {
        String authHeader = request.getHeader("Authorization");
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            return authHeader.substring(7).trim();
        }
        String queryToken = request.getParameter("token");
        if (queryToken != null && !queryToken.isBlank()) {
            return queryToken.trim();
        }
        throw new UnauthorizedException("缺少认证凭据（Authorization: Bearer <token>）");
    }
}
