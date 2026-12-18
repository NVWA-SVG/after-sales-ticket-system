package com.xhs.aftersales.text2sql;

import com.xhs.aftersales.config.AfterSalesProperties;
import com.xhs.aftersales.security.ForbiddenException;
import com.xhs.aftersales.security.JwtTokenService;
import com.xhs.aftersales.text2sql.SemanticCatalog.EntityMeta;
import com.xhs.aftersales.text2sql.SemanticCatalog.FieldMeta;
import com.xhs.aftersales.text2sql.SemanticCatalog.JoinEdge;
import com.xhs.aftersales.text2sql.model.CompiledSql;
import com.xhs.aftersales.text2sql.model.CompiledSql.ColumnMeta;
import com.xhs.aftersales.text2sql.model.DqlQuerySpec;
import com.xhs.aftersales.text2sql.model.DqlQuerySpec.AggFunc;
import com.xhs.aftersales.text2sql.model.DqlQuerySpec.AlignedFactMetric;
import com.xhs.aftersales.text2sql.model.DqlQuerySpec.FilterCondition;
import com.xhs.aftersales.text2sql.model.DqlQuerySpec.FilterOp;
import com.xhs.aftersales.text2sql.model.DqlQuerySpec.HavingCondition;
import com.xhs.aftersales.text2sql.model.DqlQuerySpec.OrderSpec;
import com.xhs.aftersales.text2sql.model.DqlQuerySpec.QueryMode;
import com.xhs.aftersales.text2sql.model.DqlQuerySpec.SelectField;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public class DqlJoinCompiler {

    private final SemanticCatalog catalog;
    private final AfterSalesProperties properties;

    public DqlJoinCompiler(SemanticCatalog catalog, AfterSalesProperties properties) {
        this.catalog = catalog;
        this.properties = properties;
    }

    public CompiledSql compile(DqlQuerySpec spec, JwtTokenService.JwtPrincipal principal) {
        if (spec.mode() == QueryMode.DIMENSION_ALIGN) {
            return compileDimensionAlign(spec, principal);
        }
        return compileStandard(spec, principal);
    }

    private CompiledSql compileStandard(DqlQuerySpec spec, JwtTokenService.JwtPrincipal principal) {
        EntityMeta rootMeta = catalog.getEntity(spec.rootEntity());
        LinkedHashMap<String, JoinStep> joins = new LinkedHashMap<>();
        Set<String> touchedEntities = new LinkedHashSet<>();
        touchedEntities.add(rootMeta.logicalName());

        List<String> selectExprs = new ArrayList<>();
        List<ColumnMeta> columns = new ArrayList<>();
        Set<String> selectAliases = new LinkedHashSet<>();
        Set<String> nonAggGroupExprs = new LinkedHashSet<>();
        boolean hasAggregate = false;

        for (SelectField sf : spec.selects()) {
            ResolvedCol col = resolveDotPath(sf.dotPath(), rootMeta.logicalName(), joins, touchedEntities);
            String expr = formatAggExpr(sf.aggFunc(), col.sqlCol());
            selectExprs.add(expr + " AS " + sf.alias());
            columns.add(new ColumnMeta(sf.alias(), sf.label()));
            selectAliases.add(sf.alias());
            if (sf.aggFunc() == AggFunc.NONE) {
                nonAggGroupExprs.add(expr);
            } else {
                hasAggregate = true;
            }
        }

        List<FilterCondition> effectiveFilters = new ArrayList<>();
        boolean rowLevelFiltered = false;
        if (isNonSupervisor(principal)) {
            assertNoAuditAccess(touchedEntities, rootMeta);
            String ownerPath = rootMeta.ownerDotPath();
            if (ownerPath == null) {
                throw new ForbiddenException("权限不足：当前角色无权访问该资源");
            }
            effectiveFilters.add(new FilterCondition(ownerPath, FilterOp.EQ, principal.userId()));
            rowLevelFiltered = true;
        }
        effectiveFilters.addAll(spec.whereFilters());

        List<String> whereClauses = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        for (FilterCondition fc : effectiveFilters) {
            ResolvedCol col = resolveDotPath(fc.dotPath(), rootMeta.logicalName(), joins, touchedEntities);
            if (isNonSupervisor(principal)) {
                assertNoAuditAccess(touchedEntities, rootMeta);
            }
            whereClauses.add(col.sqlCol() + " " + fc.op().sqlOperator() + " ?");
            params.add(fc.value());
        }

        Set<String> groupExprs = new LinkedHashSet<>();
        for (String gbPath : spec.groupByPaths()) {
            ResolvedCol col = resolveDotPath(gbPath, rootMeta.logicalName(), joins, touchedEntities);
            groupExprs.add(col.sqlCol());
        }
        if (hasAggregate) {
            groupExprs.addAll(nonAggGroupExprs);
        }

        List<String> havingClauses = new ArrayList<>();
        for (HavingCondition hc : spec.havingFilters()) {
            ResolvedCol col = resolveDotPath(hc.dotPath(), rootMeta.logicalName(), joins, touchedEntities);
            String aggExpr = formatAggExpr(hc.aggFunc(), col.sqlCol());
            havingClauses.add(aggExpr + " " + hc.op().sqlOperator() + " ?");
            params.add(hc.value());
        }

        List<String> orderClauses = new ArrayList<>();
        for (OrderSpec os : spec.orderBys()) {
            String dir = os.desc() ? "DESC" : "ASC";
            if (selectAliases.contains(os.target())) {
                orderClauses.add(os.target() + " " + dir);
            } else {
                ResolvedCol col = resolveDotPath(os.target(), rootMeta.logicalName(), joins, touchedEntities);
                orderClauses.add(col.sqlCol() + " " + dir);
            }
        }

        StringBuilder sql = new StringBuilder();
        sql.append("SELECT ").append(String.join(", ", selectExprs))
                .append(" FROM ").append(rootMeta.tableName()).append(" ").append(rootMeta.alias());

        List<String> joinPaths = new ArrayList<>();
        Set<String> involvedTables = new LinkedHashSet<>();
        involvedTables.add(rootMeta.tableName());
        for (JoinStep step : joins.values()) {
            sql.append(" ").append(step.edge().joinType())
                    .append(" ").append(step.targetEntity().tableName())
                    .append(" ").append(step.targetEntity().alias())
                    .append(" ON ").append(step.edge().onClause());
            joinPaths.add(step.edge().fromEntity() + " -> " + step.edge().toEntity() + " (" + step.edge().onClause() + ")");
            involvedTables.add(step.targetEntity().tableName());
        }

        if (!whereClauses.isEmpty()) {
            sql.append(" WHERE ").append(String.join(" AND ", whereClauses));
        }
        if (!groupExprs.isEmpty()) {
            sql.append(" GROUP BY ").append(String.join(", ", groupExprs));
        }
        if (!havingClauses.isEmpty()) {
            sql.append(" HAVING ").append(String.join(" AND ", havingClauses));
        }
        if (!orderClauses.isEmpty()) {
            sql.append(" ORDER BY ").append(String.join(", ", orderClauses));
        }

        int effectiveLimit = resolveEffectiveLimit(spec.limit());
        sql.append(" LIMIT ").append(effectiveLimit);

        return new CompiledSql(
                sql.toString(),
                params,
                joinPaths,
                new ArrayList<>(involvedTables),
                columns,
                rowLevelFiltered,
                effectiveLimit
        );
    }

    private CompiledSql compileDimensionAlign(DqlQuerySpec spec, JwtTokenService.JwtPrincipal principal) {
        EntityMeta dimMeta = catalog.getEntity(spec.dimensionEntity());
        FieldMeta dimField = dimMeta.fields().get(spec.dimensionField());
        if (dimField == null) {
            throw new IllegalArgumentException("未知维度字段：" + spec.dimensionEntity() + "." + spec.dimensionField());
        }

        boolean nonSupervisor = isNonSupervisor(principal);
        if (nonSupervisor && dimMeta.supervisorOnly()) {
            throw new ForbiddenException("权限不足：审计日志仅限 SUPERVISOR 主管角色查询");
        }

        List<Object> params = new ArrayList<>();
        Set<String> involvedTables = new LinkedHashSet<>();
        List<String> joinPaths = new ArrayList<>();
        List<ColumnMeta> columns = new ArrayList<>();
        columns.add(new ColumnMeta("grade_level", spec.dimensionLabel()));

        StringBuilder dimSub = new StringBuilder();
        dimSub.append("SELECT DISTINCT ").append(dimMeta.alias()).append(".").append(dimField.column())
                .append(" AS dim_val FROM ").append(dimMeta.tableName()).append(" ").append(dimMeta.alias());
        involvedTables.add(dimMeta.tableName());
        if (nonSupervisor && dimMeta.ownerDotPath() != null) {
            LinkedHashMap<String, JoinStep> dimJoins = new LinkedHashMap<>();
            Set<String> dimTouched = new LinkedHashSet<>(List.of(dimMeta.logicalName()));
            ResolvedCol ownerCol = resolveDotPath(dimMeta.ownerDotPath(), dimMeta.logicalName(), dimJoins, dimTouched);
            appendJoins(dimSub, dimJoins, joinPaths, involvedTables);
            dimSub.append(" WHERE ").append(ownerCol.sqlCol()).append(" = ?");
            params.add(principal.userId());
        }

        List<String> outerSelects = new ArrayList<>();
        outerSelects.add("dim.dim_val AS grade_level");

        StringBuilder outerJoins = new StringBuilder();
        List<AlignedFactMetric> facts = spec.alignedFacts();
        for (int i = 0; i < facts.size(); i++) {
            AlignedFactMetric fact = facts.get(i);
            String factAlias = "f_" + i;
            EntityMeta factRoot = catalog.getEntity(fact.factEntity());
            LinkedHashMap<String, JoinStep> factJoins = new LinkedHashMap<>();
            Set<String> factTouched = new LinkedHashSet<>(List.of(factRoot.logicalName()));

            ResolvedCol factDimCol = resolveDotPath(fact.dimensionDotPath(), factRoot.logicalName(), factJoins, factTouched);
            ResolvedCol factMetricCol = resolveDotPath(fact.metricDotPath(), factRoot.logicalName(), factJoins, factTouched);

            List<String> factWheres = new ArrayList<>();
            if (nonSupervisor) {
                assertNoAuditAccess(factTouched, factRoot);
                if (factRoot.ownerDotPath() != null) {
                    ResolvedCol ownerCol = resolveDotPath(factRoot.ownerDotPath(), factRoot.logicalName(), factJoins, factTouched);
                    factWheres.add(ownerCol.sqlCol() + " = ?");
                    params.add(principal.userId());
                }
            }
            for (FilterCondition fc : fact.factFilters()) {
                ResolvedCol fCol = resolveDotPath(fc.dotPath(), factRoot.logicalName(), factJoins, factTouched);
                factWheres.add(fCol.sqlCol() + " " + fc.op().sqlOperator() + " ?");
                params.add(fc.value());
            }

            StringBuilder factSql = new StringBuilder();
            factSql.append("SELECT ").append(factDimCol.sqlCol()).append(" AS dim_val, ")
                    .append(formatAggExpr(fact.aggFunc(), factMetricCol.sqlCol())).append(" AS ").append(fact.alias())
                    .append(" FROM ").append(factRoot.tableName()).append(" ").append(factRoot.alias());
            involvedTables.add(factRoot.tableName());
            appendJoins(factSql, factJoins, joinPaths, involvedTables);

            if (!factWheres.isEmpty()) {
                factSql.append(" WHERE ").append(String.join(" AND ", factWheres));
            }
            factSql.append(" GROUP BY ").append(factDimCol.sqlCol());

            outerJoins.append(" LEFT JOIN (").append(factSql).append(") ").append(factAlias)
                    .append(" ON dim.dim_val = ").append(factAlias).append(".dim_val");

            outerSelects.add("COALESCE(" + factAlias + "." + fact.alias() + ", 0) AS " + fact.alias());
            columns.add(new ColumnMeta(fact.alias(), fact.label()));
            joinPaths.add("ALIGN(" + fact.factEntity() + ") ON " + fact.dimensionDotPath() + " -> " + fact.alias());
        }

        int effectiveLimit = resolveEffectiveLimit(spec.limit());
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT ").append(String.join(", ", outerSelects))
                .append(" FROM (").append(dimSub).append(") dim")
                .append(outerJoins);

        if (!spec.orderBys().isEmpty()) {
            List<String> orderClauses = new ArrayList<>();
            for (OrderSpec os : spec.orderBys()) {
                orderClauses.add(os.target() + (os.desc() ? " DESC" : " ASC"));
            }
            sql.append(" ORDER BY ").append(String.join(", ", orderClauses));
        }
        sql.append(" LIMIT ").append(effectiveLimit);

        return new CompiledSql(
                sql.toString(),
                params,
                joinPaths,
                new ArrayList<>(involvedTables),
                columns,
                nonSupervisor,
                effectiveLimit
        );
    }

    private void appendJoins(
            StringBuilder sql,
            LinkedHashMap<String, JoinStep> joins,
            List<String> joinPaths,
            Set<String> involvedTables) {
        for (JoinStep step : joins.values()) {
            sql.append(" ").append(step.edge().joinType())
                    .append(" ").append(step.targetEntity().tableName())
                    .append(" ").append(step.targetEntity().alias())
                    .append(" ON ").append(step.edge().onClause());
            joinPaths.add(step.edge().fromEntity() + " -> " + step.edge().toEntity() + " (" + step.edge().onClause() + ")");
            involvedTables.add(step.targetEntity().tableName());
        }
    }

    private ResolvedCol resolveDotPath(
            String dotPath,
            String rootEntity,
            LinkedHashMap<String, JoinStep> joins,
            Set<String> touchedEntities) {
        String[] parts = dotPath.split("\\.");
        if (parts.length < 2) {
            throw new IllegalArgumentException("非法属性路径：" + dotPath);
        }
        if (!rootEntity.equals(parts[0])) {
            throw new IllegalArgumentException("属性路径 " + dotPath + " 必须以主实体 " + rootEntity + " 开头");
        }
        touchedEntities.add(rootEntity);
        for (int i = 0; i < parts.length - 2; i++) {
            String from = parts[i];
            String to = parts[i + 1];
            JoinEdge edge = catalog.findDirectEdge(from, to);
            EntityMeta targetMeta = catalog.getEntity(to);
            joins.putIfAbsent(to, new JoinStep(edge, targetMeta));
            touchedEntities.add(to);
        }
        String entityName = parts[parts.length - 2];
        String fieldName = parts[parts.length - 1];
        EntityMeta em = catalog.getEntity(entityName);
        FieldMeta fm = em.fields().get(fieldName);
        if (fm == null) {
            throw new IllegalArgumentException("未注册的字段：" + entityName + "." + fieldName);
        }
        return new ResolvedCol(em.alias() + "." + fm.column(), em, fm);
    }

    private String formatAggExpr(AggFunc agg, String sqlCol) {
        return switch (agg) {
            case NONE -> sqlCol;
            case COUNT -> "COUNT(" + sqlCol + ")";
            case SUM -> "SUM(" + sqlCol + ")";
            case AVG -> "AVG(" + sqlCol + ")";
            case MAX -> "MAX(" + sqlCol + ")";
            case MIN -> "MIN(" + sqlCol + ")";
        };
    }

    private int resolveEffectiveLimit(Integer requestedLimit) {
        int maxRows = properties.getText2sql().getMaxRows();
        if (requestedLimit == null || requestedLimit <= 0) {
            return maxRows;
        }
        return Math.min(requestedLimit, maxRows);
    }

    private boolean isNonSupervisor(JwtTokenService.JwtPrincipal principal) {
        return principal != null && !"SUPERVISOR".equals(principal.role());
    }

    private void assertNoAuditAccess(Set<String> touchedEntities, EntityMeta rootMeta) {
        if (rootMeta.supervisorOnly() || touchedEntities.contains("audit")) {
            throw new ForbiddenException("权限不足：审计日志仅限 SUPERVISOR 主管角色查询");
        }
    }

    private record JoinStep(JoinEdge edge, EntityMeta targetEntity) {}

    private record ResolvedCol(String sqlCol, EntityMeta entityMeta, FieldMeta fieldMeta) {}
}
