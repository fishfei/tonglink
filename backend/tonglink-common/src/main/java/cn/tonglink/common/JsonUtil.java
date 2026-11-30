/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.common;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON 序列化工具。
 *
 * <p>流程定义、节点配置、执行输入输出都以 JSON 字符串存库，业务层需要在
 * {@code Map}、JSON 文本与强类型对象之间来回转换，这里统一收口，避免每个模块各建一个 ObjectMapper。</p>
 */
public final class JsonUtil {

    /**
     * 全局共享实例：忽略未知字段，便于前后端字段增删时保持兼容。
     *
     * <p>注册 JavaTimeModule：数据库节点可能把 DATE/DATETIME/TIMESTAMP 读成
     * LocalDate/LocalDateTime/LocalTime，执行输入输出落库时若不注册该模块会直接序列化失败。</p>
     */
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .configure(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, false)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private JsonUtil() {
    }

    /**
     * 序列化为 JSON 文本。
     *
     * @param value 任意对象，可为 null
     * @return JSON 字符串
     * @throws ApiException 序列化失败时抛出，通常意味着对象存在循环引用
     */
    public static String stringify(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            throw new ApiException("JSON 序列化失败：" + e.getMessage());
        }
    }

    /**
     * 序列化节点输入输出时保留预览片段，避免几万行数据整块塞进执行记录。
     *
     * <p>节点输出是行列表，全量落库会让单次执行产生十几 MB 的 input_json/output_json，
     * 日志页一次性拉取并格式化时浏览器会直接卡死。这里只保留前 {@code maxRows} 行、
     * 最多 {@code maxChars} 个字符，并在结果里标明总行数与截断状态；完整数据仍然保留在
     * 执行引擎的内存里供下游节点正常使用，截断只影响「留在日志里给人类看」的那一份。</p>
     *
     * @param value    原始节点输入/输出，通常是 {@code List<Map<String,Object>>}
     * @param maxRows  最多保留行数
     * @param maxChars 预览文本字符上限
     * @return JSON 文本；未超限时与原 {@link #stringify(Object)} 完全一致
     */
    public static String stringifyPreview(Object value, int maxRows, int maxChars) {
        if (!(value instanceof List<?> rows)) {
            return stringify(value);
        }
        if (rows.size() <= maxRows) {
            String full = stringify(rows);
            return full.length() <= maxChars ? full : previewOf(rows, rows.size(), maxRows, maxChars);
        }
        return previewOf(rows, rows.size(), maxRows, maxChars);
    }

    /** 组装截断后的预览对象：行数与字符数同时受限。 */
    private static String previewOf(List<?> rows, int totalRows, int maxRows, int maxChars) {
        List<Object> preview = new ArrayList<>();
        int used = 0;
        for (Object row : rows) {
            if (preview.size() >= maxRows) {
                break;
            }
            String one = stringify(row);
            if (!preview.isEmpty() && used + one.length() > maxChars) {
                break;
            }
            preview.add(row);
            used += one.length() + 1;
        }
        Map<String, Object> wrapper = new LinkedHashMap<>();
        wrapper.put("truncated", true);
        wrapper.put("totalRows", totalRows);
        wrapper.put("preview", preview);
        return stringify(wrapper);
    }

    /**
     * 反序列化为指定类型。
     *
     * @param json JSON 文本，空串返回 null
     * @param type 目标类型
     * @return 对象实例，入参为空时为 null
     */
    public static <T> T parse(String json, Class<T> type) {
        try {
            return json == null || json.isBlank() ? null : MAPPER.readValue(json, type);
        } catch (Exception e) {
            throw new ApiException("JSON 解析失败：" + e.getMessage());
        }
    }

    /** 反序列化为泛型类型，例如 {@code Map<String, Object>}。 */
    public static <T> T parse(String json, TypeReference<T> type) {
        try {
            return json == null || json.isBlank() ? null : MAPPER.readValue(json, type);
        } catch (Exception e) {
            throw new ApiException("JSON 解析失败：" + e.getMessage());
        }
    }

    /**
     * 把任意对象转成 Map。
     *
     * <p>用于处理请求体中既可能是对象、也可能是字符串的配置字段。</p>
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> toMap(Object value) {
        if (value == null) {
            return Map.of();
        }
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        Map<String, Object> parsed = parse(stringify(value), new TypeReference<Map<String, Object>>() {
        });
        return parsed == null ? Map.of() : parsed;
    }

    /** 把 JSON 文本解析成树模型，便于读取宽松结构的 LLM 响应。 */
    public static JsonNode tree(String json) {
        return parse(json, JsonNode.class);
    }

    /** 暴露底层 Mapper，供需要流式读写的场景使用（如加载 classpath 资源）。 */
    public static ObjectMapper mapper() {
        return MAPPER;
    }
}
