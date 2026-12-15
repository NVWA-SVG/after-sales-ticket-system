package com.xhs.aftersales.controller;

import com.xhs.aftersales.config.AfterSalesProperties;
import com.xhs.aftersales.security.JwtTokenService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final JwtTokenService jwtTokenService;
    private final AfterSalesProperties properties;

    public AuthController(JwtTokenService jwtTokenService, AfterSalesProperties properties) {
        this.jwtTokenService = jwtTokenService;
        this.properties = properties;
    }

    public record TokenRequest(
            @NotNull(message = "userId 不能为空") Long userId,
            @NotBlank(message = "role 不能为空") String role
    ) {}

    @PostMapping("/token")
    public Map<String, Object> issueToken(@Valid @RequestBody TokenRequest request) {
        String normalizedRole = request.role().trim().toUpperCase();
        String token = jwtTokenService.issueToken(request.userId(), normalizedRole);
        return Map.of(
                "token", token,
                "userId", request.userId(),
                "role", normalizedRole,
                "expiresInSeconds", properties.getSecurity().getJwtExpireSeconds()
        );
    }
}
