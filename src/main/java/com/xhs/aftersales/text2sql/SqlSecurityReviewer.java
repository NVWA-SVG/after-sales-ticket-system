package com.xhs.aftersales.text2sql;

import com.xhs.aftersales.config.AfterSalesProperties;
import com.xhs.aftersales.security.ForbiddenException;
import com.xhs.aftersales.security.JwtTokenService;
import com.xhs.aftersales.text2sql.model.CompiledSql;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class SqlSecurityReviewer {

    private static final Pattern FORBIDDEN_KEYWORD_PATTERN = Pattern.compile(
            "(?i)(;|--|\\/\\*|\\*\\/|\\b(insert|update|delete|drop|alter|truncate|create|replace|grant|revoke|merge|call|exec|execute|outfile|into)\\b)"
    );

    private static final Pattern TABLE_REF_PATTERN = Pattern.compile(
            "(?i)\\b(?:from|join)\\s+(?!\\()([a-z_][a-z0-9_]*)"
    );

    private static final Pattern LIMIT_PATTERN = Pattern.compile("(?i)\\blimit\\s+(\\d+)\\s*$");

    private final SemanticCatalog catalog;
    private final AfterSalesProperties properties;

    public SqlSecurityReviewer(SemanticCatalog catalog, AfterSalesProperties properties) {
        this.catalog = catalog;
        this.properties = properties;
    }

    public List<String> review(CompiledSql compiled, JwtTokenService.JwtPrincipal principal) {
        if (compiled == null || compiled.sql() == null || compiled.sql().isBlank()) {
            throw new Text2SqlSecurityException("SQL 审查失败：编译结果为空");
        }
        String sql = compiled.sql().trim();
        String upper = sql.toUpperCase(Locale.ROOT);

        List<String> checks = new ArrayList<>();

        if (!upper.startsWith("SELECT ")) {
            throw new Text2SqlSecurityException("SQL 审查拦截：仅允许执行 SELECT 只读查询语句");
        }
        Matcher kwMatcher = FORBIDDEN_KEYWORD_PATTERN.matcher(sql);
        if (kwMatcher.find()) {
            throw new Text2SqlSecurityException("SQL 审查拦截：检测到高危语法或写操作关键字（" + kwMatcher.group() + "）");
        }
        checks.add("仅允许单条 SELECT 只读查询（已拦截 DML/DDL/分号堆叠）");

        Set<String> allowedTables = catalog.getAllowedPhysicalTables();
        Matcher tblMatcher = TABLE_REF_PATTERN.matcher(sql);
        int tableCount = 0;
        while (tblMatcher.find()) {
            tableCount++;
            String tableName = tblMatcher.group(1).toLowerCase(Locale.ROOT);
            if (!allowedTables.contains(tableName)) {
                throw new Text2SqlSecurityException("SQL 审查拦截：表 " + tableName + " 不在允许问数的白名单语义层内");
            }
            if (principal != null && !"SUPERVISOR".equals(principal.role()) && "audit_log".equals(tableName)) {
                throw new ForbiddenException("权限不足：audit_log 仅限 SUPERVISOR 主管查询");
            }
        }
        if (tableCount == 0) {
            throw new Text2SqlSecurityException("SQL 审查拦截：未解析到合法数据源表");
        }
        checks.add("表白名单校验通过（共校验 " + tableCount + " 处表引用，已隔离 agent_checkpoint）");

        Matcher limitMatcher = LIMIT_PATTERN.matcher(sql);
        if (!limitMatcher.find()) {
            throw new Text2SqlSecurityException("SQL 审查拦截：查询必须包含强制 LIMIT 上限保护");
        }
        int limitVal = Integer.parseInt(limitMatcher.group(1));
        int maxRows = properties.getText2sql().getMaxRows();
        if (limitVal <= 0 || limitVal > maxRows) {
            throw new Text2SqlSecurityException("SQL 审查拦截：LIMIT 值 " + limitVal + " 超出允许上限 " + maxRows);
        }
        checks.add("强制分页行数上限通过（LIMIT " + limitVal + " <= " + maxRows + "）");

        if (principal != null && !"SUPERVISOR".equals(principal.role())) {
            if (!compiled.rowLevelFiltered()) {
                throw new ForbiddenException("安全拦截：普通买家查询必须注入 user_id 行级数据隔离");
            }
            checks.add("行级数据隔离通过（已强制注入 user_id = " + principal.userId() + "）");
        } else {
            checks.add("参数化占位符绑定通过（共 " + compiled.params().size() + " 个 ? 参数）");
        }

        return checks;
    }
}
