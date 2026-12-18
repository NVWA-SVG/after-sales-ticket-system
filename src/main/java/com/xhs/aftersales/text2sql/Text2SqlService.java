package com.xhs.aftersales.text2sql;

import com.xhs.aftersales.security.ForbiddenException;
import com.xhs.aftersales.security.JwtTokenService;
import com.xhs.aftersales.service.AuditLogService;
import com.xhs.aftersales.text2sql.model.CompiledSql;
import com.xhs.aftersales.text2sql.model.DqlQuerySpec;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class Text2SqlService {

    private final NaturalLanguageParserPort nlqParser;
    private final DqlJoinCompiler dqlJoinCompiler;
    private final SqlSecurityReviewer securityReviewer;
    private final SafeSqlExecutor safeSqlExecutor;
    private final SemanticCatalog semanticCatalog;
    private final AuditLogService auditLogService;

    public Text2SqlService(
            NaturalLanguageParserPort nlqParser,
            DqlJoinCompiler dqlJoinCompiler,
            SqlSecurityReviewer securityReviewer,
            SafeSqlExecutor safeSqlExecutor,
            SemanticCatalog semanticCatalog,
            AuditLogService auditLogService) {
        this.nlqParser = nlqParser;
        this.dqlJoinCompiler = dqlJoinCompiler;
        this.securityReviewer = securityReviewer;
        this.safeSqlExecutor = safeSqlExecutor;
        this.semanticCatalog = semanticCatalog;
        this.auditLogService = auditLogService;
    }

    public Map<String, Object> query(String question, JwtTokenService.JwtPrincipal principal) {
        long start = System.currentTimeMillis();
        String actor = principal != null ? principal.role() + ":" + principal.userId() : "ANONYMOUS";

        try {
            DqlQuerySpec spec = nlqParser.parse(question);
            CompiledSql compiled = dqlJoinCompiler.compile(spec, principal);
            List<String> securityChecks = securityReviewer.review(compiled, principal);
            List<Map<String, Object>> rows = safeSqlExecutor.execute(compiled);

            long latencyMs = System.currentTimeMillis() - start;
            String summary = buildSummary(spec, compiled, rows);

            auditLogService.record(
                    null,
                    null,
                    "TEXT2SQL_QUERY",
                    "actor=" + actor + ", template=" + spec.templateId()
                            + ", rows=" + rows.size() + ", question=" + truncate(question, 120),
                    latencyMs
            );

            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("question", question);
            resp.put("templateId", spec.templateId());
            resp.put("queryMode", spec.mode().name());
            resp.put("normalizedIntent", spec.normalizedIntent());
            resp.put("dqlExpression", spec.dqlExpression());
            resp.put("joinPaths", compiled.joinPaths());
            resp.put("involvedTables", compiled.involvedTables());
            resp.put("sql", compiled.sql());
            resp.put("params", compiled.params());
            resp.put("securityChecks", securityChecks);
            resp.put("rowLevelFiltered", compiled.rowLevelFiltered());
            resp.put("columns", compiled.columns());
            resp.put("rows", rows);
            resp.put("rowCount", rows.size());
            resp.put("summary", summary);
            resp.put("latencyMs", latencyMs);
            return resp;
        } catch (Text2SqlSecurityException | ForbiddenException ex) {
            long latencyMs = System.currentTimeMillis() - start;
            auditLogService.record(
                    null,
                    null,
                    "TEXT2SQL_BLOCKED",
                    "actor=" + actor + ", reason=" + ex.getMessage() + ", question=" + truncate(question, 120),
                    latencyMs
            );
            throw ex;
        }
    }

    public Map<String, Object> getSchema() {
        return semanticCatalog.describeSchema();
    }

    public List<Map<String, String>> getExamples() {
        return nlqParser.listExamples();
    }

    private String buildSummary(DqlQuerySpec spec, CompiledSql compiled, List<Map<String, Object>> rows) {
        if (rows.isEmpty()) {
            return "已完成语义编译（" + spec.mode().name() + "）与安全审查，当前条件下暂无匹配数据（0 条）。";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("查询完成：共返回 ").append(rows.size()).append(" 条结果");
        if (!compiled.joinPaths().isEmpty()) {
            sb.append("，DQL 确定性编译自动推导 ").append(compiled.joinPaths().size()).append(" 条关联路径");
        }
        if (compiled.rowLevelFiltered()) {
            sb.append("（已强制启用买家行级数据隔离）");
        }
        sb.append("。首行示例：");
        Map<String, Object> first = rows.get(0);
        int shown = 0;
        for (CompiledSql.ColumnMeta col : compiled.columns()) {
            if (shown >= 3) break;
            Object val = first.get(col.key());
            if (val != null) {
                if (shown > 0) sb.append("，");
                sb.append(col.label()).append("=").append(val);
                shown++;
            }
        }
        sb.append("。");
        return sb.toString();
    }

    private String truncate(String s, int maxLen) {
        if (s == null) return "";
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "...";
    }
}
