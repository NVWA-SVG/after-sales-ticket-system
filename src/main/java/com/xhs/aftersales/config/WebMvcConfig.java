package com.xhs.aftersales.config;

import com.xhs.aftersales.web.JwtAuthInterceptor;
import com.xhs.aftersales.web.TraceIdInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final TraceIdInterceptor traceIdInterceptor;
    private final JwtAuthInterceptor jwtAuthInterceptor;

    public WebMvcConfig(TraceIdInterceptor traceIdInterceptor, JwtAuthInterceptor jwtAuthInterceptor) {
        this.traceIdInterceptor = traceIdInterceptor;
        this.jwtAuthInterceptor = jwtAuthInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(traceIdInterceptor)
                .addPathPatterns("/**")
                .order(1);

        registry.addInterceptor(jwtAuthInterceptor)
                .addPathPatterns("/api/v1/tickets/**", "/api/v1/approvals/**", "/api/v1/text2sql/**")
                .order(2);
    }
}
