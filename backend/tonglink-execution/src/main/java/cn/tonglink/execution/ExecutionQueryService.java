/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.execution;

import cn.tonglink.common.ApiException;
import cn.tonglink.common.Codes;
import cn.tonglink.model.entity.Execution;
import cn.tonglink.model.entity.ExecutionLog;
import cn.tonglink.model.entity.ExecutionNode;
import cn.tonglink.model.entity.Flow;
import cn.tonglink.repository.ExecutionRepository;
import cn.tonglink.repository.FlowRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 执行记录查询服务。
 *
 * <p>原来 ExecutionController 直接持有 ExecutionRepository / FlowRepository 并做 19 处查询，
 * 现在全部收拢到这里。查询方法统一只读事务，写标签单独一个读写事务，
 * Controller 只依赖 Service。</p>
 */
@Service
public class ExecutionQueryService {

    private final ExecutionRepository repo;
    private final FlowRepository flows;

    public ExecutionQueryService(ExecutionRepository repo, FlowRepository flows) {
        this.repo = repo;
        this.flows = flows;
    }

    /** 执行列表，支持按流程与状态过滤。 */
    @Transactional(readOnly = true)
    public List<Execution> list(String flowId, String status, int limit) {
        return repo.executions(flowId, status, Math.min(Math.max(limit, 1), 1000));
    }

    /**
     * 分页查询执行记录，并补齐 tags 与流程图快照。
     *
     * <p>优先本次执行的图快照；老记录没有快照时按版本号取当时冻结的发布图；
     * 都没有才退到流程当前图，保证历史日志不会被后续编排改变。</p>
     */
    @Transactional(readOnly = true)
    public Map<String, Object> page(String flowId, String status, String tag,
                                    String timeFrom, String timeTo, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(size, 1), 200);
        long total = repo.count(flowId, status, tag, timeFrom, timeTo);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Execution e : repo.executionsPage(flowId, status, safePage, safeSize,
                tag, timeFrom, timeTo)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", e.id());
            item.put("flowId", e.flowId());
            item.put("flowVersion", e.flowVersion());
            item.put("triggerType", e.triggerType());
            item.put("status", e.status());
            item.put("startTime", e.startTime());
            item.put("endTime", e.endTime());
            item.put("records", e.records());
            item.put("errorSummary", e.errorSummary());
            item.put("tags", repo.tags(e.id()));
            item.put("graphJson", resolveGraph(e));
            items.add(item);
        }
        return Map.of(
                "items", items,
                "total", total,
                "page", safePage,
                "size", safeSize,
                "totalPages", Math.max(1, (total + safeSize - 1) / safeSize));
    }

    /** 解析执行对应的流程图快照。 */
    private String resolveGraph(Execution e) {
        String graph = repo.graph(e.id());
        if ((graph == null || graph.isBlank()) && e.flowVersion() > 0) {
            graph = flows.versionGraph(e.flowId(), e.flowVersion());
        }
        if (graph == null || graph.isBlank()) {
            Flow flow = flows.flow(e.flowId());
            if (flow != null) {
                graph = flow.graphJson();
            }
        }
        return graph;
    }

    /** 执行标签。 */
    @Transactional(readOnly = true)
    public List<String> tags(String id) {
        return repo.tags(id);
    }

    /** 保存执行标签，返回保存后的标签列表。 */
    @Transactional
    public List<String> setTags(String id, List<String> tags) {
        if (repo.execution(id) == null) {
            throw new ApiException(Codes.NOT_FOUND, "执行记录不存在");
        }
        List<String> safeTags = tags == null ? List.of() : tags;
        repo.setTags(id, safeTags);
        return repo.tags(id);
    }

    /** 执行详情。 */
    @Transactional(readOnly = true)
    public Execution get(String id) {
        Execution e = repo.execution(id);
        if (e == null) {
            throw new ApiException(Codes.NOT_FOUND, "执行记录不存在");
        }
        return e;
    }

    /** 节点时间线。 */
    @Transactional(readOnly = true)
    public List<ExecutionNode> nodes(String id) {
        return repo.nodes(id);
    }

    /** 节点时间线分页，只返回元信息。 */
    @Transactional(readOnly = true)
    public Map<String, Object> nodePage(String id, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(size, 1), 100);
        long total = repo.nodeCount(id);
        return Map.of(
                "items", repo.nodePage(id, safePage, safeSize),
                "total", total,
                "page", safePage,
                "size", safeSize,
                "totalPages", Math.max(1, (total + safeSize - 1) / safeSize));
    }

    /** 单个节点的输入/输出。 */
    @Transactional(readOnly = true)
    public ExecutionNode node(String id, String recordId) {
        ExecutionNode node = repo.node(id, recordId);
        if (node == null) {
            throw new ApiException(Codes.NOT_FOUND, "节点记录不存在");
        }
        return node;
    }

    /** 执行日志，{@code after} 用于增量拉取。 */
    @Transactional(readOnly = true)
    public List<ExecutionLog> logs(String id, long after, int limit) {
        return repo.logs(id, after, Math.min(Math.max(limit, 1), 2000));
    }

    /** 执行日志分页。 */
    @Transactional(readOnly = true)
    public Map<String, Object> logPage(String id, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(size, 1), 500);
        long total = repo.logCount(id);
        return Map.of(
                "items", repo.logPage(id, safePage, safeSize),
                "total", total,
                "page", safePage,
                "size", safeSize,
                "totalPages", Math.max(1, (total + safeSize - 1) / safeSize));
    }
}
