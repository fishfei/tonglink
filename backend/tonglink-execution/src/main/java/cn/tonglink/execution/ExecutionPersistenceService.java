/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.execution;

import cn.tonglink.common.IdUtil;
import cn.tonglink.common.JsonUtil;
import cn.tonglink.model.entity.Execution;
import cn.tonglink.model.entity.ExecutionLog;
import cn.tonglink.model.entity.ExecutionNode;
import cn.tonglink.model.entity.Flow;
import cn.tonglink.model.entity.WaitState;
import cn.tonglink.repository.ExecutionRepository;
import cn.tonglink.repository.FlowRepository;
import java.time.LocalDateTime;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 执行期持久化服务：把执行引擎里零散的数据库写入收拢成带 @Transactional 的 Service 方法。
 *
 * <p>执行引擎 {@link ExecutionService} 会在一次运行中执行外部节点（HTTP/OPC UA/LLM 等），
 * 不能把整个执行循环包进一个长事务。这里按「一次状态变更」为边界提供短事务：
 * 节点记录、日志序号分配+落库、等待断点（删旧+插新）、执行状态与流程统计。
 * 这样事务边界仍然全部落在 Service 层，又不会在外部 I/O 期间持有数据库锁。</p>
 */
@Service
public class ExecutionPersistenceService {

    private final ExecutionRepository executions;
    private final FlowRepository flows;

    public ExecutionPersistenceService(ExecutionRepository executions, FlowRepository flows) {
        this.executions = executions;
        this.flows = flows;
    }

    /**
     * 创建一次执行：执行记录、图快照与初始输入在同一事务内落库。
     *
     * <p>调用方必须等本方法返回（事务已提交）后再把执行 ID 投递到队列，
     * 否则消费者可能先于提交读到记录，导致执行永远停在 PENDING。</p>
     */
    @Transactional
    public void createExecution(Execution e, String graphJson, String inputJson) {
        executions.saveExecution(e);
        executions.saveGraph(e.id(), graphJson);
        if (inputJson != null && !inputJson.isBlank()) {
            executions.saveInput(e.id(), inputJson);
        }
    }

    /**
     * 写执行日志，返回落库后的日志对象，供调用方发布事件。
     *
     * <p>序号由调用方在事务外算出：SQLite 下「同一事务先 SELECT 再 INSERT」会触发锁升级死锁，
     * 直接返回 SQLITE_BUSY（忙等待超时也救不了）。</p>
     */
    @Transactional
    public ExecutionLog appendLog(String executionId, String nodeId, String level,
                                  String message, long seq) {
        String safeNodeId = nodeId == null ? "" : nodeId;
        String safeLevel = level == null ? "INFO" : level;
        String safeMessage = message == null ? "" : message;
        ExecutionLog entry = new ExecutionLog(IdUtil.next(), executionId, safeNodeId, seq,
                safeLevel, safeMessage, now());
        executions.saveLog(entry);
        return entry;
    }

    /** 保存节点执行结果。 */
    @Transactional
    public void saveNodeRecord(ExecutionNode node) {
        executions.saveNode(node);
    }

    /** 保存延时断点（仓库内部是 DELETE + INSERT，必须在一个事务内）。 */
    @Transactional
    public void saveWaitState(WaitState wait) {
        executions.saveWait(wait);
    }

    /** 删除延时断点。 */
    @Transactional
    public void deleteWait(String executionId) {
        executions.deleteWait(executionId);
    }

    /** 完成延时节点时补齐节点记录。 */
    @Transactional
    public void completeNode(String executionId, String nodeId, long durationMs, String outputJson) {
        executions.completeNode(executionId, nodeId, durationMs, outputJson);
    }

    /** 更新执行状态。 */
    @Transactional
    public void updateExecutionStatus(Execution e, String status, String error, long records) {
        Execution updated = new Execution(e.id(), e.flowId(), e.flowVersion(), e.triggerType(),
                status, e.startTime(), now(), records > 0 ? records : e.records(), error,
                e.idempotencyKey());
        executions.updateExecution(updated);
    }

    /** 标记失败并写错误日志，两步在同一事务内完成。 */
    @Transactional
    public void markFailed(Execution execution, String error, long seq) {
        updateExecutionStatus(execution, "FAILED", error, 0L);
        appendLog(execution.id(), null, "ERROR", "执行失败：" + error, seq);
    }

    /**
     * 执行成功收尾：状态、汇总日志、流程累计统计与指标点在同一事务内完成。
     *
     * @param updateStats 从节点发起的调试执行不传 true，避免污染流程累计统计
     */
    @Transactional
    public void finishExecution(Execution e, long records, Flow flow, boolean updateStats, long seq) {
        updateExecutionStatus(e, "SUCCESS", null, records);
        appendLog(e.id(), null, "INFO", "执行成功，共采集/写入 " + records + " 条", seq);
        if (updateStats) {
            // 只更新统计字段：调度器在提交执行前已推进 next_run，整行覆盖会把它回退成旧值
            flows.updateFlowStats(flow.id(), now(), flow.records() + records);
            executions.saveMetric(now(), flow.id(), null,
                    JsonUtil.stringify(Map.of("projectId",
                            flow.projectId() == null ? "" : flow.projectId())),
                    JsonUtil.stringify(Map.of("records", records)));
        }
    }

    private static String now() {
        return LocalDateTime.now().withNano(0).toString();
    }
}
