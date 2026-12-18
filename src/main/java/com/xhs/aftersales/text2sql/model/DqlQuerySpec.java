package com.xhs.aftersales.text2sql.model;

import java.util.List;

public record DqlQuerySpec(
        QueryMode mode,
        String templateId,
        String normalizedIntent,
        String dqlExpression,
        String rootEntity,
        String dimensionEntity,
        String dimensionField,
        String dimensionLabel,
        List<SelectField> selects,
        List<FilterCondition> whereFilters,
        List<String> groupByPaths,
        List<HavingCondition> havingFilters,
        List<OrderSpec> orderBys,
        List<AlignedFactMetric> alignedFacts,
        Integer limit
) {
    public enum QueryMode {
        STANDARD,
        DIMENSION_ALIGN
    }

    public enum AggFunc {
        NONE,
        COUNT,
        SUM,
        AVG,
        MAX,
        MIN
    }

    public enum FilterOp {
        EQ("="),
        NEQ("<>"),
        GT(">"),
        GTE(">="),
        LT("<"),
        LTE("<="),
        LIKE("LIKE");

        private final String sqlOperator;

        FilterOp(String sqlOperator) {
            this.sqlOperator = sqlOperator;
        }

        public String sqlOperator() {
            return sqlOperator;
        }
    }

    public record SelectField(String dotPath, AggFunc aggFunc, String alias, String label) {}

    public record FilterCondition(String dotPath, FilterOp op, Object value) {}

    public record HavingCondition(AggFunc aggFunc, String dotPath, FilterOp op, Object value) {}

    public record OrderSpec(String target, boolean desc) {}

    public record AlignedFactMetric(
            String factEntity,
            String dimensionDotPath,
            String metricDotPath,
            AggFunc aggFunc,
            String alias,
            String label,
            List<FilterCondition> factFilters
    ) {}
}
