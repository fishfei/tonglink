/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.repository;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 执行日志保留策略仓储。
 *
 * <p>设置只有一行（id 固定 default），未写入时按代码默认值 7 天处理，老库启动即可用，无需迁移。
 * 清理用一条 {@code IN (子查询)} 批量删除， SQLite / PostgreSQL 均兼容；关联表先删，
 * 主表最后删，避免留下孤儿记录。</p>
 */
@Repository
public class RetentionRepository {

    /** 未在库里配置时的默认保留天数。 */
    public static final int DEFAULT_DAYS = 7;
    /** 允许的最小/最大保留天数，防止误填 0 或超大值。 */
    public static final int MIN_DAYS = 1;
    public static final int MAX_DAYS = 3650;

    private static final String ID = "default";

    private final JdbcTemplate jdbc;

    public RetentionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 读取保留天数；未配置或数值异常时回退默认值。 */
    public int days() {
        Integer value = jdbc.query("SELECT days FROM retention_settings WHERE id=?",
                rs -> rs.next() ? rs.getInt(1) : null, ID);
        if (value == null || value < MIN_DAYS || value > MAX_DAYS) {
            return DEFAULT_DAYS;
        }
        return value;
    }

    /** 保存保留天数（upsert），返回保存后的值。 */
    public int saveDays(int days) {
        int value = Math.max(MIN_DAYS, Math.min(MAX_DAYS, days));
        String now = LocalDateTime.now().withNano(0).toString();
        int updated = jdbc.update("UPDATE retention_settings SET days=?, updated_at=? WHERE id=?",
                value, now, ID);
        if (updated == 0) {
            jdbc.update("INSERT INTO retention_settings(id, days, updated_at) VALUES(?,?,?)",
                    ID, value, now);
        }
        return value;
    }

    /** 设置视图：保留天数 + 更新时间。 */
    public Map<String, Object> view() {
        Map<String, Object> result = new LinkedHashMap<>();
        Integer days = jdbc.query("SELECT days FROM retention_settings WHERE id=?",
                rs -> rs.next() ? rs.getInt(1) : null, ID);
        result.put("days", days == null ? DEFAULT_DAYS : days);
        result.put("minDays", MIN_DAYS);
        result.put("maxDays", MAX_DAYS);
        String updated = jdbc.query("SELECT updated_at FROM retention_settings WHERE id=?",
                rs -> rs.next() ? rs.getString(1) : null, ID);
        result.put("updatedAt", updated);
        return result;
    }

    /**
     * 删除截止时间之前开始的全部执行及其关联数据。
     *
     * <p>先删 5 张子表（用 execution id 子查询），再删主表；metric_point 没有 execution_id，
     * 按时间戳删除。返回被删除的执行数。</p>
     *
     * @param cutoff 形如 2026-11-23T00:00:00 的截断时间
     */
    public Map<String, Object> deleteBefore(String cutoff) {
        Map<String, Object> result = new LinkedHashMap<>();
        String ids = "SELECT id FROM execution WHERE start_time<?";
        result.put("logs", jdbc.update("DELETE FROM execution_log WHERE execution_id IN (" + ids + ")", cutoff));
        result.put("nodes", jdbc.update("DELETE FROM execution_node WHERE execution_id IN (" + ids + ")", cutoff));
        result.put("graphs", jdbc.update("DELETE FROM execution_graph WHERE execution_id IN (" + ids + ")", cutoff));
        result.put("inputs", jdbc.update("DELETE FROM execution_input WHERE execution_id IN (" + ids + ")", cutoff));
        result.put("waits", jdbc.update("DELETE FROM execution_wait WHERE execution_id IN (" + ids + ")", cutoff));
        result.put("executions", jdbc.update("DELETE FROM execution WHERE start_time<?", cutoff));
        result.put("metrics", jdbc.update("DELETE FROM metric_point WHERE ts<?", cutoff));
        return result;
    }

    /** 统计将被清理的执行数与采集指标数，供页面预览或测试断言。 */
    public Map<String, Object> countBefore(String cutoff) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("executions", jdbc.queryForObject(
                "SELECT COUNT(1) FROM execution WHERE start_time<?", Long.class, cutoff));
        result.put("metrics", jdbc.queryForObject(
                "SELECT COUNT(1) FROM metric_point WHERE ts<?", Long.class, cutoff));
        return result;
    }

    /** 当前库里最早/最晚的执行开始时间，页面展示数据范围用。 */
    public Map<String, Object> executionRange() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("earliest", jdbc.query("SELECT MIN(start_time) FROM execution",
                rs -> rs.next() ? rs.getString(1) : null));
        result.put("latest", jdbc.query("SELECT MAX(start_time) FROM execution",
                rs -> rs.next() ? rs.getString(1) : null));
        return result;
    }
}
