package com.xhs.aftersales.text2sql.model;

import java.util.List;

public record CompiledSql(
        String sql,
        List<Object> params,
        List<String> joinPaths,
        List<String> involvedTables,
        List<ColumnMeta> columns,
        boolean rowLevelFiltered,
        int effectiveLimit
) {
    public record ColumnMeta(String key, String label) {}
}
