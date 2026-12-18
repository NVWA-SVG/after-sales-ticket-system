package com.xhs.aftersales.controller;

import com.xhs.aftersales.security.JwtTokenService;
import com.xhs.aftersales.text2sql.Text2SqlService;
import com.xhs.aftersales.web.JwtAuthInterceptor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/text2sql")
public class Text2SqlController {

    private final Text2SqlService text2SqlService;

    public Text2SqlController(Text2SqlService text2SqlService) {
        this.text2SqlService = text2SqlService;
    }

    public record Text2SqlQueryRequest(@NotBlank(message = "question 不能为空") String question) {}

    @PostMapping("/query")
    public Map<String, Object> query(
            @Valid @RequestBody Text2SqlQueryRequest request,
            @RequestAttribute(name = JwtAuthInterceptor.AUTH_PRINCIPAL_ATTR, required = false) JwtTokenService.JwtPrincipal principal) {
        return text2SqlService.query(request.question(), principal);
    }

    @GetMapping("/schema")
    public Map<String, Object> schema() {
        return text2SqlService.getSchema();
    }

    @GetMapping("/examples")
    public List<Map<String, String>> examples() {
        return text2SqlService.getExamples();
    }
}
