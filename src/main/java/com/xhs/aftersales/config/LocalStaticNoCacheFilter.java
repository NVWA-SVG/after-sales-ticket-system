package com.xhs.aftersales.config;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
@Profile("local")
public class LocalStaticNoCacheFilter implements Filter {

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (request instanceof HttpServletRequest req && response instanceof HttpServletResponse resp) {
            String uri = req.getRequestURI();
            if ("/".equals(uri) || "/approvals".equals(uri)
                    || uri.endsWith(".html") || uri.endsWith(".js") || uri.endsWith(".css")) {
                resp.setHeader("Cache-Control", "no-store, no-cache, must-revalidate, max-age=0");
                resp.setHeader("Pragma", "no-cache");
                resp.setDateHeader("Expires", 0);
            }
            if ("/api/v1/orders".equals(uri) || "/api/v1/auth/token".equals(uri)) {
                resp.setHeader("Clear-Site-Data", "\"cache\"");
            }
        }
        chain.doFilter(request, response);
    }
}
