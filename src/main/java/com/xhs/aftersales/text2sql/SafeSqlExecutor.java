package com.xhs.aftersales.text2sql;

import com.xhs.aftersales.config.AfterSalesProperties;
import com.xhs.aftersales.text2sql.model.CompiledSql;
import com.xhs.aftersales.text2sql.model.CompiledSql.ColumnMeta;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class SafeSqlExecutor {

    private final JdbcTemplate jdbcTemplate;
    private final AfterSalesProperties properties;

    public SafeSqlExecutor(JdbcTemplate jdbcTemplate, AfterSalesProperties properties) {
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> execute(CompiledSql compiled) {
        int timeoutSeconds = properties.getText2sql().getQueryTimeoutSeconds();
        List<Object> params = compiled.params();
        List<ColumnMeta> columns = compiled.columns();

        return jdbcTemplate.query(
                connection -> {
                    PreparedStatement ps = connection.prepareStatement(compiled.sql());
                    ps.setQueryTimeout(timeoutSeconds);
                    for (int i = 0; i < params.size(); i++) {
                        ps.setObject(i + 1, params.get(i));
                    }
                    return ps;
                },
                (rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 0; i < columns.size(); i++) {
                        String key = columns.get(i).key();
                        Object val = rs.getObject(i + 1);
                        if (val instanceof Timestamp ts) {
                            String formatted = ts.toLocalDateTime().toString().replace('T', ' ');
                            val = formatted.length() > 19 ? formatted.substring(0, 19) : formatted;
                        }
                        row.put(key, val);
                    }
                    return row;
                }
        );
    }
}
