/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.execution;

import cn.tonglink.common.ApiException;
import cn.tonglink.common.Codes;
import cn.tonglink.common.JsonUtil;
import cn.tonglink.common.Result;
import cn.tonglink.model.entity.Execution;
import cn.tonglink.model.entity.ExecutionLog;
import cn.tonglink.model.entity.ExecutionNode;
import cn.tonglink.repository.ExecutionRepository;
import cn.tonglink.repository.FlowRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.core.type.TypeReference;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 执行接口：手动运行、执行列表与详情、节点时间线、日志。
 *
 * <p>{@code POST /flows/{id}/run} 挂在执行模块而不是流程模块，是因为它的核心语义是
 * 「产生一次执行」而非修改流程定义。</p>
 */
@RestController
public class ExecutionController {

    private final ExecutionService service;
    private final ExecutionRepository repo;
    private final FlowRepository flows;

    public ExecutionController(ExecutionService service, ExecutionRepository repo, FlowRepository flows) {
        this.service = service;
        this.repo = repo;
        this.flows = flows;
    }

    /**
     * 手动运行流程。
     *
     * @param body 可选 {@code {triggerType, idempotencyKey}}
     * @return 新建的执行记录（PENDING），前端据此轮询状态或订阅 WebSocket
     */
    @PostMapping("/api/v1/flows/{id}/run")
    public Result<Execution> run(@PathVariable String id,
                                 @RequestBody(required = false) Map<String, String> body) {
        String trigger = body == null ? "manual" : body.getOrDefault("triggerType", "manual");
        String key = body == null ? null : body.get("idempotencyKey");
        return Result.ok(service.submit(id, trigger, key));
    }

    /**
     * 从画布上选中的节点发起执行。
     *
     * <p>请求体：{@code {graph: {...}, input: [...]}}。graph 直接取画布当前草稿，
     * 因此刚改过但尚未保存的配置也能立即生效；input 是可选的测试输入行。
     * 执行范围由后端按节点类型推导：触发节点连带下游，其他节点连带上游。</p>
     */
    @PostMapping("/api/v1/flows/{id}/nodes/{nodeId}/run")
    public Result<Execution> runNode(@PathVariable String id,
                                     @PathVariable String nodeId,
                                     @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> req = body == null ? Map.of() : body;
        Object graph = req.get("graph");
        if (graph == null) {
            throw new ApiException(Codes.VALIDATION, "缺少流程图 graph");
        }
        Object input = req.get("input");
        List<Map<String, Object>> rows = input == null ? List.of()
                : JsonUtil.parse(JsonUtil.stringify(input),
                        new TypeReference<List<Map<String, Object>>>() { });
        return Result.ok(service.submitNode(id, nodeId, JsonUtil.stringify(graph), rows));
    }

    /** 执行列表，支持按流程与状态过滤。 */
    @GetMapping("/api/v1/executions")
    public Result<List<Execution>> list(@RequestParam(required = false) String flowId,
                                        @RequestParam(required = false) String status,
                                        @RequestParam(defaultValue = "100") int limit) {
        return Result.ok(repo.executions(flowId, status, Math.min(Math.max(limit, 1), 1000)));
    }

    /**
     * 分页查询执行记录。
     *
     * <p>执行日志页默认走这个接口：一次只取一页，避免历史执行几千条时整表渲染卡死浏览器。
     * 旧的 {@code /executions} 保留，供看板与脚本做小批量拉取。</p>
     */
    @GetMapping("/api/v1/executions/page")
    public Result<Map<String, Object>> page(@RequestParam(required = false) String flowId,
                                             @RequestParam(required = false) String status,
                                             @RequestParam(required = false) String tag,
                                             @RequestParam(required = false) String timeFrom,
                                             @RequestParam(required = false) String timeTo,
                                             @RequestParam(defaultValue = "1") int page,
                                             @RequestParam(defaultValue = "20") int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(size, 1), 200);
        long total = repo.count(flowId, status, tag, timeFrom, timeTo);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Execution e : repo.executionsPage(flowId, status, safePage, safeSize, tag, timeFrom, timeTo)) {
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
            // 优先本次执行的图快照；老记录没有快照时按版本号取当时冻结的发布图。
            String graph = repo.graph(e.id());
            if ((graph == null || graph.isBlank()) && e.flowVersion() > 0) {
                graph = flows.versionGraph(e.flowId(), e.flowVersion());
            }
            // 更早的记录既没有快照也没有版本图，退到流程当前图，至少让流程图能展示；
            // 有快照/版本图时绝不走这一步，避免历史图随编排变化。
            if (graph == null || graph.isBlank()) {
                var flow = flows.flow(e.flowId());
                if (flow != null) graph = flow.graphJson();
            }
            item.put("graphJson", graph);
            items.add(item);
        }
        Map<String, Object> data = Map.of(
                "items", items,
                "total", total,
                "page", safePage,
                "size", safeSize,
                "totalPages", Math.max(1, (total + safeSize - 1) / safeSize));
        return Result.ok(data);
    }

    /** 给执行记录打标签（用于日志检索与列表标识）。 */
    @PostMapping("/api/v1/executions/{id}/tags")
    public Result<List<String>> saveTags(@PathVariable String id,
                                          @RequestBody Map<String, List<String>> body) {
        if (repo.execution(id) == null) {
            throw new ApiException(Codes.NOT_FOUND, "执行记录不存在");
        }
        List<String> tags = body == null ? List.of() : body.getOrDefault("tags", List.of());
        repo.setTags(id, tags);
        return Result.ok(repo.tags(id));
    }

    /** 执行详情。 */
    @GetMapping("/api/v1/executions/{id}")
    public Result<Execution> get(@PathVariable String id) {
        Execution e = repo.execution(id);
        if (e == null) {
            throw new ApiException(Codes.NOT_FOUND, "执行记录不存在");
        }
        return Result.ok(e);
    }

    /** 节点时间线（兼容旧调用，不含大 I/O 的分页请走 /nodes/page）。 */
    @GetMapping("/api/v1/executions/{id}/nodes")
    public Result<List<ExecutionNode>> nodes(@PathVariable String id) {
        return Result.ok(repo.nodes(id));
    }

    /**
     * 节点时间线分页，只返回元信息。
     *
     * <p>大批量执行的节点记录可能有几十条，每条自带输入/输出 JSON。日志页先拿这一份轻量
     * 列表画图，用户点开某个节点时才去 {@code /nodes/{recordId}/io} 取该节点的预览。</p>
     */
    @GetMapping("/api/v1/executions/{id}/nodes/page")
    public Result<Map<String, Object>> nodePage(@PathVariable String id,
                                                @RequestParam(defaultValue = "1") int page,
                                                @RequestParam(defaultValue = "20") int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(size, 1), 100);
        long total = repo.nodeCount(id);
        return Result.ok(Map.of(
                "items", repo.nodePage(id, safePage, safeSize),
                "total", total,
                "page", safePage,
                "size", safeSize,
                "totalPages", Math.max(1, (total + safeSize - 1) / safeSize)));
    }

    /** 单个节点的输入/输出（写入端已截断为预览），按需加载。 */
    @GetMapping("/api/v1/executions/{id}/nodes/{recordId}/io")
    public Result<ExecutionNode> nodeIo(@PathVariable String id, @PathVariable String recordId) {
        ExecutionNode node = repo.node(id, recordId);
        if (node == null) {
            throw new ApiException(Codes.NOT_FOUND, "节点记录不存在");
        }
        return Result.ok(node);
    }

    /** 执行日志，{@code after} 用于增量拉取。 */
    @GetMapping("/api/v1/executions/{id}/logs")
    public Result<List<ExecutionLog>> logs(@PathVariable String id,
                                           @RequestParam(defaultValue = "0") long after,
                                           @RequestParam(defaultValue = "500") int limit) {
        return Result.ok(repo.logs(id, after, Math.min(Math.max(limit, 1), 2000)));
    }

    /** 执行日志分页，供日志页分批加载，避免一次渲染上千行。 */
    @GetMapping("/api/v1/executions/{id}/logs/page")
    public Result<Map<String, Object>> logPage(@PathVariable String id,
                                               @RequestParam(defaultValue = "1") int page,
                                               @RequestParam(defaultValue = "100") int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(size, 1), 500);
        long total = repo.logCount(id);
        return Result.ok(Map.of(
                "items", repo.logPage(id, safePage, safeSize),
                "total", total,
                "page", safePage,
                "size", safeSize,
                "totalPages", Math.max(1, (total + safeSize - 1) / safeSize)));
    }
}
