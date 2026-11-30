/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.connector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 循环分批节点：切批与批次大小夹紧的工具方法。 */
class LoopExecutorTest {

    @Test
    void batchSizeClampedToValidRange() {
        assertEquals(500, LoopExecutor.batchSize(Map.of()));
        assertEquals(7, LoopExecutor.batchSize(Map.of("batchSize", 7)));
        // 非法值回退默认
        assertEquals(500, LoopExecutor.batchSize(Map.of("batchSize", "abc")));
        // 超过上限夹紧到 5000，低于下限夹紧到 1
        assertEquals(5000, LoopExecutor.batchSize(Map.of("batchSize", 99999)));
        assertEquals(1, LoopExecutor.batchSize(Map.of("batchSize", 0)));
    }

    @Test
    void takeSplitsInputIntoBatches() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            rows.add(Map.of("n", i));
        }
        assertEquals(3, LoopExecutor.take(rows, 3, 0, 3).size());
        assertEquals(3, LoopExecutor.take(rows, 3, 3, 6).size());
        assertEquals(1, LoopExecutor.take(rows, 3, 6, 7).size());
        // 不修改原始输入
        assertEquals(7, rows.size());
    }

    @Test
    void decorateAddsLoopMetadataWithoutLosingFields() {
        List<Map<String, Object>> batch = List.of(Map.of("n", 1));
        List<Map<String, Object>> decorated = LoopExecutor.decorate(batch, 2, 5);
        assertEquals(1, decorated.get(0).get("n"));
        assertEquals(2, decorated.get(0).get("__loopBatch"));
        assertEquals(5, decorated.get(0).get("__loopTotal"));
        // 原始行未被污染
        assertTrue(batch.get(0).get("__loopBatch") == null);
    }
}
