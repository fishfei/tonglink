/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.connector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** 分页读取模式：按数据源方言生成分页 SQL，且不重复追加已有分页。 */
class JdbcExecutorPagingTest {

    private static final String SQL = "SELECT id, name FROM material ORDER BY id";
    private static final Map<String, Object> PAGED = Map.of("paged", true);

    @Test
    void mysqlAndPostgresUseLimitOffset() {
        String expected = SQL + " LIMIT {{ $json.pageSize }} OFFSET {{ $json.pageOffset }}";
        assertEquals(expected, JdbcExecutor.pagedSql(SQL, "mysql", PAGED));
        assertEquals(expected, JdbcExecutor.pagedSql(SQL, "postgres", PAGED));
    }

    @Test
    void oracleUsesFetchNextAndAddsOrderByWhenMissing() {
        String expected = SQL
                + " OFFSET {{ $json.pageOffset }} ROWS FETCH NEXT {{ $json.pageSize }} ROWS ONLY";
        assertEquals(expected, JdbcExecutor.pagedSql(SQL, "oracle", PAGED));
        assertEquals("SELECT id, name FROM material ORDER BY 1"
                        + " OFFSET {{ $json.pageOffset }} ROWS FETCH NEXT {{ $json.pageSize }} ROWS ONLY",
                JdbcExecutor.pagedSql("SELECT id, name FROM material", "oracle", PAGED));
    }

    @Test
    void sqlServerUsesFetchNextAndAddsOrderByWhenMissing() {
        String expected = SQL
                + " OFFSET {{ $json.pageOffset }} ROWS FETCH NEXT {{ $json.pageSize }} ROWS ONLY";
        assertEquals(expected, JdbcExecutor.pagedSql(SQL, "sqlserver", PAGED));
        assertEquals("SELECT id, name FROM material ORDER BY (SELECT 0)"
                        + " OFFSET {{ $json.pageOffset }} ROWS FETCH NEXT {{ $json.pageSize }} ROWS ONLY",
                JdbcExecutor.pagedSql("SELECT id, name FROM material", "sqlserver", PAGED));
    }

    @Test
    void existingPagingIsNotDuplicated() {
        String limitSql = SQL + " LIMIT {{ $json.pageSize }} OFFSET {{ $json.pageOffset }}";
        assertEquals(limitSql, JdbcExecutor.pagedSql(limitSql, "mysql", PAGED));

        String fetchSql = SQL
                + " OFFSET {{ $json.pageOffset }} ROWS FETCH NEXT {{ $json.pageSize }} ROWS ONLY";
        assertEquals(fetchSql, JdbcExecutor.pagedSql(fetchSql, "oracle", PAGED));

        String rowNumberSql = "SELECT * FROM (SELECT t.*, ROW_NUMBER() OVER (ORDER BY id) rn"
                + " FROM material t) WHERE rn > {{ $json.pageOffset }}";
        assertEquals(rowNumberSql, JdbcExecutor.pagedSql(rowNumberSql, "sqlserver", PAGED));
    }

    @Test
    void disabledPagingKeepsSqlUntouched() {
        String raw = "SELECT id, name FROM material";
        assertEquals(raw, JdbcExecutor.pagedSql(raw, "mysql", Map.of("paged", false)));
        assertFalse(JdbcExecutor.pagedSql(raw, "mysql", Map.of()).contains("LIMIT"));
    }
}
