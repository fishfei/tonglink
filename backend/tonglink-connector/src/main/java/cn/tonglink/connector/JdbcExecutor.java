/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.connector;

import cn.tonglink.common.JsonUtil;
import cn.tonglink.datasource.DataSourceService;
import cn.tonglink.model.entity.DataSource;
import cn.tonglink.repository.MetaRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * JDBC 节点执行器：数据库查询/写入与时序库写入。
 *
 * <p>SQL 由节点配置拼装（表名、字段、WHERE、自定义语句）。这类拼接在受控的企业内网工具中
 * 是必要的灵活性，但必须提醒：节点配置等同 SQL 权限，应通过只读账号与字段白名单收敛风险。</p>
 *
 * <p>轻量模式下的降级策略：示例数据源指向内网地址（如 {@code 10.20.x.x}），本机不可达时
 * 返回带 {@code simulated} 标记的模拟结果，使演示流程可以跑通；真实可达的库则走真实执行。</p>
 */
@Component
public class JdbcExecutor implements NodeExecutor {

    private static final Logger log = LoggerFactory.getLogger(JdbcExecutor.class);

    private final MetaRepository meta;
    private final DataSourceService sources;
    private final JdbcConnectionPool pool;

    public JdbcExecutor(MetaRepository meta, DataSourceService sources, JdbcConnectionPool pool) {
        this.meta = meta;
        this.sources = sources;
        this.pool = pool;
    }

    @Override
    public Set<String> supports() {
        return Set.of("source:mysql", "source:oracle", "source:postgres", "source:sqlserver",
                "output:timeseries");
    }

    @Override
    public ExecResult execute(ExecContext context, Map<String, Object> config,
                              List<Map<String, Object>> input) {
        // 时序输出节点没有 operation 字段，但语义就是写入，默认按 insert 处理
        String subtype = context.node() == null ? "" : context.node().subtype();
        String defaultOperation = "timeseries".equals(subtype) ? "insert" : "select";
        String operation = String.valueOf(config.getOrDefault("operation", defaultOperation));
        String connectionId = String.valueOf(
                config.getOrDefault("connection", config.getOrDefault("datasource", "")));

        DataSource source = connectionId.isBlank() ? null : meta.source(connectionId);
        Map<String, Object> conn = source == null ? Map.of() : sources.connectionFields(connectionId);
        String jdbcUrl = String.valueOf(conn.getOrDefault("jdbcUrl", ""));
        // 分页语法由数据源类型决定：MySQL/PostgreSQL 用 LIMIT/OFFSET，
        // Oracle/SQL Server 用 OFFSET/FETCH，未知类型保持 LIMIT/OFFSET 兼容旧行为。
        String dialect = dialect(subtype, source == null ? "" : source.protocol(), jdbcUrl);

        // 执行前把 SQL 中的 {{ $json.xxx }} 占位符替换为第一行输入值，支持分页拉取。
        Map<String, Object> bindings = input == null || input.isEmpty() ? Map.of() : input.get(0);
        String sql = renderSql(buildSql(operation, config, input, dialect), bindings);
        if (source == null) {
            return simulated(context, operation, sql, "未绑定可用的数据源");
        }
        if (jdbcUrl.isBlank()) {
            return simulated(context, operation, sql, "数据源未配置 jdbcUrl");
        }

        try (Connection c = pool.borrow(jdbcUrl,
                String.valueOf(conn.getOrDefault("username", "")),
                String.valueOf(conn.getOrDefault("password", "")));
             Statement statement = c.createStatement()) {
            statement.setQueryTimeout(30);
            // 批量写入：把大批输入切成多条 SQL 分别执行，避免单条语句过大触发包大小/超时限制。
            // 查询类语句只有一条，直接走单条执行路径。
            List<String> statements = isWrite(operation) ? batchStatements(operation, config, input) : List.of(sql);
            long totalAffected = 0;
            List<Map<String, Object>> firstRows = null;
            for (String one : statements) {
                boolean hasResultSet = statement.execute(one);
                if (hasResultSet) {
                    firstRows = readRows(statement.getResultSet());
                } else {
                    totalAffected += Math.max(0, statement.getUpdateCount());
                }
            }
            if (firstRows != null) {
                return new ExecResult(firstRows, null);
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("affected", totalAffected);
            row.put("batches", statements.size());
            row.put("sql", sql.length() > 500 ? sql.substring(0, 500) + "..." : sql);
            return new ExecResult(List.of(row), null);
        } catch (Exception e) {
            // 演示流程可降级；测试/生产流程把 simulateOnError 设为 false，让失败真实暴露
            boolean simulate = Boolean.parseBoolean(
                    String.valueOf(config.getOrDefault("simulateOnError", "true")));
            log.warn("JDBC 节点执行失败{}：{}（{}）", simulate ? "，降级为模拟" : "", sql, e.getMessage());
            if (!simulate) {
                throw new IllegalStateException("数据库写入失败：" + e.getMessage());
            }
            return simulated(context, operation, sql, e.getMessage());
        }
    }

    /** 把 ResultSet 转成行列表。 */
    private List<Map<String, Object>> readRows(ResultSet rs) throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>();
        ResultSetMetaData metaData = rs.getMetaData();
        int columns = metaData.getColumnCount();
        while (rs.next()) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 1; i <= columns; i++) {
                row.put(metaData.getColumnLabel(i), rs.getObject(i));
            }
            rows.add(row);
        }
        return rows;
    }

    /**
     * 模拟结果：结构与真实查询一致（写入类返回 affected，查询类返回若干行），
     * 并显式标注 {@code simulated=true} 与原因，便于排查「为什么数据看起来是假的」。
     */
    private ExecResult simulated(ExecContext context, String operation, String sql, String reason) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("simulated", true);
        row.put("reason", reason);
        row.put("sql", sql == null ? "" : sql.substring(0, Math.min(500, sql.length())));
        row.put("ts", LocalDateTime.now().withNano(0).toString());
        if ("select".equalsIgnoreCase(operation) || "execute".equalsIgnoreCase(operation)) {
            row.put("rows", List.of(Map.of("id", 1, "status", "DEMO", "note", "本地模拟数据")));
        } else {
            row.put("affected", 1);
        }
        return new ExecResult(List.of(row), null);
    }

    /** 写操作才需要分批处理；查询类保持单条。 */
    private boolean isWrite(String operation) {
        String op = operation == null ? "" : operation.toLowerCase();
        return op.equals("insert") || op.equals("update") || op.equals("delete");
    }

    /**
     * 把大批写入切成多条 SQL。每批条数来自节点配置 {@code batchSize}，默认 1000，
     * 上限 5000（与 LoopExecutor 一致）。固定 values 的单行写入不切分。
     */
    private List<String> batchStatements(String operation, Map<String, Object> config,
                                         List<Map<String, Object>> input) {
        String table = String.valueOf(config.getOrDefault("table", "plant.events"));
        String columns = String.valueOf(config.getOrDefault("columns", "*"));
        String where = String.valueOf(config.getOrDefault("where", "1=1"));
        if ("null".equals(where) || where.isBlank()) {
            where = "1=1";
        }
        if (!"insert".equalsIgnoreCase(operation)) {
            // update / delete 通常是全表或条件操作，保持单条由 SQL 自身的 WHERE 控制
            return List.of(buildSql(operation, config, input, "standard"));
        }
        Map<String, Object> fixed = asMap(config.get("values"));
        if (fixed != null && !fixed.isEmpty()) {
            return List.of(buildSql(operation, config, input, "standard"));
        }
        int batchSize = batchSize(config);
        int total = input == null ? 0 : input.size();
        if (total == 0) {
            return List.of(buildSql(operation, config, input, "standard"));
        }
        List<String> list = new ArrayList<>();
        for (int from = 0; from < total; from += batchSize) {
            int to = Math.min(from + batchSize, total);
            list.add(renderSql(insertSql(table, columns, config, input, from, to),
                    input.get(from)));
        }
        return list;
    }

    /** 解析写入批次大小，限制在 1 ~ 5000。 */
    private int batchSize(Map<String, Object> config) {
        long raw;
        try {
            raw = Long.parseLong(String.valueOf(config.getOrDefault("batchSize", 1000)).trim());
        } catch (NumberFormatException e) {
            raw = 1000;
        }
        return (int) Math.max(1, Math.min(raw, 5000));
    }

    /**
     * 把 SQL 中的 {@code {{ $json.xxx }}} 占位符替换成第一行输入值。
     *
     * <p>用于分页拉取等动态场景：节点配置里的 SQL 是静态的，但可以用上游输出把
     * WHERE / LIMIT 的参数带进来。找不到的键替换为空串，数字直接渲染，字符串做转义。</p>
     */
    private String renderSql(String sql, Map<String, Object> bindings) {
        if (sql == null || sql.isBlank() || bindings == null || bindings.isEmpty()) {
            return sql;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\{\\{\\s*\\$json\\.([A-Za-z0-9_]+)\\s*\\}\\}").matcher(sql);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String key = m.group(1);
            Object value = bindings.get(key);
            String rendered = value == null ? "" : String.valueOf(value).replace("'", "''");
            m.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(rendered));
        }
        m.appendTail(out);
        return out.toString();
    }

    /**
     * 按操作类型拼装 SQL。
     *
     * @param operation select / insert / update / delete / execute
     */
    private String buildSql(String operation, Map<String, Object> config,
                            List<Map<String, Object>> input, String dialect) {
        String table = String.valueOf(config.getOrDefault("table", "plant.events"));
        String columns = String.valueOf(config.getOrDefault("columns", "*"));
        String where = String.valueOf(config.getOrDefault("where", "1=1"));
        if ("null".equals(where) || where.isBlank()) {
            where = "1=1";
        }
        return switch (operation.toLowerCase()) {
            case "insert" -> insertSql(table, columns, config, input);
            case "update" -> "UPDATE " + table + " SET " + valuesToSet(config.get("values"))
                    + " WHERE " + where;
            case "delete" -> "DELETE FROM " + table + " WHERE " + where;
            case "execute" -> pagedSql(String.valueOf(config.getOrDefault("sql", "SELECT 1")),
                    dialect, config);
            default -> pagedSql("SELECT " + columns + " FROM " + table + " WHERE " + where,
                    dialect, config);
        };
    }

    /**
     * 从节点子类型、数据源协议或 JDBC URL 推断 SQL 方言。
     * 优先看显式协议名，避免 JDBC URL 写法差异导致误判。
     */
    private static String dialect(String subtype, String protocol, String jdbcUrl) {
        String text = ((subtype == null ? "" : subtype) + " "
                + (protocol == null ? "" : protocol) + " "
                + (jdbcUrl == null ? "" : jdbcUrl)).toLowerCase();
        if (text.contains("oracle")) {
            return "oracle";
        }
        if (text.contains("sqlserver") || text.contains("sql server") || text.contains("mssql")) {
            return "sqlserver";
        }
        if (text.contains("postgres")) {
            return "postgres";
        }
        if (text.contains("mysql") || text.contains("mariadb")) {
            return "mysql";
        }
        return "standard";
    }

    /**
     * 分页读取模式下按数据源方言追加分页语法。pageSize/pageOffset 由循环节点每轮注入。
     * 用户已经写了分页语句（LIMIT、OFFSET/FETCH、ROW_NUMBER）时不再重复追加。
     */
    static String pagedSql(String sql, String dialect, Map<String, Object> config) {
        if (!Boolean.parseBoolean(String.valueOf(config.getOrDefault("paged", false)))) {
            return sql;
        }
        String base = sql == null ? "" : sql.stripTrailing();
        while (base.endsWith(";")) {
            base = base.substring(0, base.length() - 1).stripTrailing();
        }
        if (hasPaging(base)) {
            return base;
        }
        String offset = " OFFSET {{ $json.pageOffset }} ROWS FETCH NEXT {{ $json.pageSize }} ROWS ONLY";
        return switch (dialect == null ? "standard" : dialect) {
            case "oracle" -> base + (hasOrderBy(base) ? "" : " ORDER BY 1") + offset;
            case "sqlserver" -> base + (hasOrderBy(base) ? "" : " ORDER BY (SELECT 0)") + offset;
            default -> base + " LIMIT {{ $json.pageSize }} OFFSET {{ $json.pageOffset }}";
        };
    }

    /** 判断 SQL 是否已经包含分页写法，避免二次追加。 */
    private static boolean hasPaging(String sql) {
        String lower = sql.toLowerCase().replaceAll("\\s+", " ");
        return lower.contains(" limit ")
                || lower.contains(" fetch next ")
                || lower.contains(" fetch first ")
                || lower.contains("row_number()")
                || lower.contains("rownumber()")
                || (lower.contains(" offset ") && (lower.contains(" rows ") || lower.contains(" fetch ")));
    }

    /** Oracle/SQL Server 的 OFFSET/FETCH 需要 ORDER BY；缺失时补一个占位排序保证语法合法。 */
    private static boolean hasOrderBy(String sql) {
        return java.util.regex.Pattern.compile("(?i)\\border\\s+by\\b").matcher(sql).find();
    }

    /**
     * 生成 INSERT 语句。
     *
     * <p>两种模式：配置了固定 values 时写单行；未配置 values 且有上游输入时，
     * 按 columns 把每一条输入行写成一批 VALUES。天气入库这类场景必须用后一种模式，
     * 否则 MySQL 节点只会重复写入配置里的静态占位值。</p>
     */
    private String insertSql(String table, String columns, Map<String, Object> config,
                             List<Map<String, Object>> input) {
        return insertSql(table, columns, config, input,
                0, input == null ? 0 : input.size());
    }

    /** 生成 INSERT 语句，只写入 [from, to) 区间的输入行（供分批执行使用）。 */
    private String insertSql(String table, String columns, Map<String, Object> config,
                             List<Map<String, Object>> input, int from, int to) {
        Map<String, Object> fixed = asMap(config.get("values"));
        if (fixed != null && !fixed.isEmpty()) {
            return "INSERT INTO " + table + " (" + columns + ") VALUES (" + valuesClause(config) + ")";
        }
        if (input == null || input.isEmpty()) {
            return "INSERT INTO " + table + " (" + columns + ") VALUES ('demo')";
        }
        List<String> cols = insertColumns(columns, input);
        StringBuilder sql = new StringBuilder("INSERT INTO ").append(table)
                .append(" (").append(String.join(",", cols)).append(") VALUES ");
        int rows = 0;
        for (int i = from; i < to && i < input.size(); i++) {
            if (rows > 0) sql.append(',');
            sql.append('(');
            for (int j = 0; j < cols.size(); j++) {
                if (j > 0) sql.append(',');
                sql.append(literal(input.get(i).get(cols.get(j))));
            }
            sql.append(')');
            rows++;
        }
        return sql.toString();
    }

    /** INSERT 字段列表：优先用配置，未配置时取第一条输入的全部字段。 */
    private List<String> insertColumns(String columns, List<Map<String, Object>> input) {
        List<String> result;
        if (columns == null || columns.isBlank() || "*".equals(columns)) {
            result = input.isEmpty() ? List.of() : new ArrayList<>(input.get(0).keySet());
        } else {
            result = java.util.Arrays.stream(columns.split(","))
                    .map(String::trim).filter(s -> !s.isEmpty()).toList();
        }
        // 过滤 Loop 节点注入的批次元信息，避免被当作业务字段写入目标表
        return result.stream()
                .filter(c -> !c.startsWith("__loop"))
                .toList();
    }

    /** 把值转成 SQL 字面量；数字/布尔不加引号，null 写 NULL，字符串做转义。 */
    private String literal(Object value) {
        if (value == null) return "NULL";
        if (value instanceof Number || value instanceof Boolean) return String.valueOf(value);
        return "'" + String.valueOf(value).replace("'", "''") + "'";
    }

    /** 生成 INSERT 的 VALUES 片段。 */
    private String valuesClause(Map<String, Object> config) {
        Map<String, Object> values = asMap(config.get("values"));
        if (values == null || values.isEmpty()) {
            return "'demo'";
        }
        return String.join(",", values.values().stream()
                .map(v -> "'" + String.valueOf(v).replace("'", "''") + "'")
                .toList());
    }

    /** 生成 UPDATE 的 SET 片段。 */
    private String valuesToSet(Object raw) {
        Map<String, Object> values = asMap(raw);
        if (values == null || values.isEmpty()) {
            return "updated_at = CURRENT_TIMESTAMP";
        }
        return String.join(",", values.entrySet().stream()
                .map(e -> e.getKey() + "='" + String.valueOf(e.getValue()).replace("'", "''") + "'")
                .toList());
    }

    /** 配置里的写入值既可能是对象，也可能是 JSON 文本。 */
    private Map<String, Object> asMap(Object raw) {
        if (raw instanceof Map<?, ?>) {
            return JsonUtil.toMap(raw);
        }
        String text = String.valueOf(raw);
        if (text.startsWith("{") && text.endsWith("}")) {
            try {
                return JsonUtil.parse(text, new TypeReference<Map<String, Object>>() {
                });
            } catch (Exception e) {
                return null;
            }
        }
        return null;
    }
}
