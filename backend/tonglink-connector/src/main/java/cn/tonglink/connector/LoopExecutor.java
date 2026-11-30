/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.connector;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 循环节点执行器：把上游数据切成小批，逐批驱动下游循环体。
 *
 * <p>节点自身只负责「切批」与
 * 「判断是否还有下一批」，真正的多轮迭代由执行引擎通过 loop 节点的回边驱动。这样下游
 * 写入节点每轮只拿到 batchSize 条数据，避免单条巨型 INSERT 触发包大小/超时问题。</p>
 *
 * <p>执行引擎在首次到达 loop 节点时调用 {@link #slice} 切出第一批并把剩余数据记入迭代
 * 状态；循环体执行完沿回边再次到达时，引擎调用 {@link #slice} 取下一批；全部切完后从
 * done 端口放行。节点执行器本身保持无状态。</p>
 */
@Component
public class LoopExecutor implements NodeExecutor {

    /** 默认每批 500 条；与历史写入上限保持一致。 */
    public static final int DEFAULT_BATCH_SIZE = 500;
    /** 单批硬上限，防止一次产生过大的 SQL / 内存占用。 */
    public static final int MAX_BATCH_SIZE = 5000;

    @Override
    public Set<String> supports() {
        return Set.of("logic:loop");
    }

    @Override
    public ExecResult execute(ExecContext context, Map<String, Object> config,
                              List<Map<String, Object>> input) {
        // 真正的切批与迭代由 ExecutionService 驱动（需要跨轮次维护状态）。
        // 这里只做透传，保证节点在无回边的简单图里也能单独执行。
        return NodeExecutor.pass(input);
    }

    /**
     * 从配置解析每批条数，限制在 1 ~ {@link #MAX_BATCH_SIZE}。
     */
    public static int batchSize(Map<String, Object> config) {
        long raw;
        try {
            raw = Long.parseLong(String.valueOf(config.getOrDefault("batchSize", DEFAULT_BATCH_SIZE)).trim());
        } catch (NumberFormatException e) {
            raw = DEFAULT_BATCH_SIZE;
        }
        return (int) Math.max(1, Math.min(raw, MAX_BATCH_SIZE));
    }

    /**
     * 从输入列表按 [from, to) 切出一批。返回的是新列表，不修改入参。
     *
     * @param input 全部待处理数据
     * @param from  起始下标（含）
     * @param to    结束下标（不含）
     * @return 当前批
     */
    public static List<Map<String, Object>> take(List<Map<String, Object>> input,
                                                  int batchSize, int from, int to) {
        if (input == null || input.isEmpty() || from >= to) {
            return List.of();
        }
        int end = Math.min(to, input.size());
        return new ArrayList<>(input.subList(Math.max(0, from), end));
    }

    /**
     * 去掉已切走的前 n 条，得到剩余数据。
     */
    public static List<Map<String, Object>> drop(List<Map<String, Object>> input, int n) {
        if (input == null || n <= 0 || n >= input.size()) {
            return List.of();
        }
        return new ArrayList<>(input.subList(n, input.size()));
    }

    /** 把一个批次的每行打上循环元信息，便于下游日志追踪（不改动原始字段）。 */
    public static List<Map<String, Object>> decorate(List<Map<String, Object>> batch,
                                                      int batchIndex, int totalBatches) {
        List<Map<String, Object>> decorated = new ArrayList<>();
        for (Map<String, Object> row : batch) {
            Map<String, Object> copy = new LinkedHashMap<>(row);
            copy.put("__loopBatch", batchIndex);
            copy.put("__loopTotal", totalBatches);
            decorated.add(copy);
        }
        return decorated;
    }
}
