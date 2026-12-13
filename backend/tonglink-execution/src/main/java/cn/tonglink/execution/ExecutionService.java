/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.execution;

import cn.tonglink.common.ApiException;
import cn.tonglink.common.Codes;
import cn.tonglink.common.IdUtil;
import cn.tonglink.common.JsonUtil;
import cn.tonglink.common.TransactionSupport;
import cn.tonglink.connector.NodeExecutor;
import cn.tonglink.connector.NodeExecutorRegistry;
import cn.tonglink.connector.NodeLogException;
import cn.tonglink.connector.WaitSignal;
import cn.tonglink.model.entity.Execution;
import cn.tonglink.model.entity.ExecutionLog;
import cn.tonglink.model.entity.ExecutionNode;
import cn.tonglink.model.entity.Flow;
import cn.tonglink.model.entity.Variable;
import cn.tonglink.model.entity.WaitState;
import cn.tonglink.model.flow.FlowGraph;
import cn.tonglink.model.flow.GraphEdge;
import cn.tonglink.model.flow.GraphNode;
import cn.tonglink.queue.ExecutionQueue;
import cn.tonglink.repository.ExecutionRepository;
import cn.tonglink.repository.FlowRepository;
import cn.tonglink.repository.MetaRepository;
import cn.tonglink.workflow.FlowService;
import com.fasterxml.jackson.core.type.TypeReference;
import jakarta.annotation.PostConstruct;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 执行引擎：把流程图变成一次可暂停、可恢复的运行。
 *
 * <p>生命周期：</p>
 * <ol>
 *   <li>{@link #submit} 落库 PENDING 记录并投递队列，立即返回执行 ID；</li>
 *   <li>队列消费者调用 {@link #execute}，按拓扑序逐节点执行并写节点记录与日志；</li>
 *   <li>延时节点抛出 {@link WaitSignal} 时，把进度快照落库、标记 WAITING 并释放线程；</li>
 *   <li>{@link #resumeDue} 由调度器周期调用，到期的执行重新入队并从断点继续；</li>
 *   <li>失败立即中断并标记 FAILED，成功则汇总采集条数、刷新流程统计。</li>
 * </ol>
 *
 * <p>数据流约定：节点输出是「行列表」。条件节点返回按端口分组的 branches，
 * 连线声明的 sourceHandle 会精确匹配对应分组，从而实现逐条数据的分支路由。</p>
 */
@Service
public class ExecutionService {

    private static final Logger log = LoggerFactory.getLogger(ExecutionService.class);

    /** 毫秒精度的 ISO 时间：保证 1 毫秒的延时也不会被截断成 0，且字符串比较仍正确。 */
    private static final java.time.format.DateTimeFormatter TIME_FORMAT =
            java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS");

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<Map<String, Object>>> ROWS_TYPE = new TypeReference<>() {};
    private static final TypeReference<Map<String, String>> STRINGS_TYPE = new TypeReference<>() {};
    private static final TypeReference<Map<String, List<Map<String, Object>>>> ROWS_MAP_TYPE =
            new TypeReference<>() {};
    private static final TypeReference<Map<String, Map<String, List<Map<String, Object>>>>> BRANCHES_TYPE =
            new TypeReference<>() {};

    private final ExecutionRepository executions;
    private final FlowRepository flowsRepo;
    private final MetaRepository meta;
    private final ExecutionPersistenceService persistence;
    private final FlowService flowService;
    private final NodeExecutorRegistry executorRegistry;
    private final ExecutionQueue queue;
    private final ExecutionEventBus bus;

    /**
     * RUNNING 超过该时长视为卡死（进程被强制结束、队列消费者丢失等）。
     * 默认 30 分钟：大于绝大多数单次执行的耗时，又不至于让残留记录永久挡住定时触发。
     */
    private final long runningStaleMs;

    /** 节点输入输出落库时保留的预览行数，防止大批量数据把执行记录撑爆。 */
    private final int ioPreviewRows;

    /** 节点输入输出预览的字符上限。 */
    private final int ioPreviewChars;

    public ExecutionService(ExecutionRepository executions, FlowRepository flowsRepo,
                            MetaRepository meta, ExecutionPersistenceService persistence,
                            FlowService flowService,
                            NodeExecutorRegistry executorRegistry, ExecutionQueue queue,
                            ExecutionEventBus bus,
                            @Value("${tonglink.execution.running-stale-ms:1800000}") long runningStaleMs,
                            @Value("${tonglink.execution.io-preview-rows:20}") int ioPreviewRows,
                            @Value("${tonglink.execution.io-preview-chars:200000}") int ioPreviewChars) {
        this.executions = executions;
        this.flowsRepo = flowsRepo;
        this.meta = meta;
        this.persistence = persistence;
        this.flowService = flowService;
        this.executorRegistry = executorRegistry;
        this.queue = queue;
        this.bus = bus;
        this.runningStaleMs = Math.max(60_000L, runningStaleMs);
        this.ioPreviewRows = Math.max(1, ioPreviewRows);
        this.ioPreviewChars = Math.max(1000, ioPreviewChars);
    }

    /** 应用启动后注册消费者，开始处理队列中的任务。 */
    @PostConstruct
    public void startConsumer() {
        queue.consume(this::execute);
    }

    /**
     * 提交一次执行。
     *
     * @param flowId         流程 ID
     * @param triggerType    manual / schedule / kafka / mqtt / webhook
     * @param idempotencyKey 幂等键，可为 null
     * @return 已落库的 PENDING 记录
     */
    public Execution submit(String flowId, String triggerType, String idempotencyKey) {
        return submit(flowId, triggerType, idempotencyKey, List.of(), null);
    }

    /** 提交一次带初始数据的执行，供 Kafka / MQTT 等外部触发器使用。 */
    public Execution submit(String flowId, String triggerType, String idempotencyKey,
                            List<Map<String, Object>> input) {
        return submit(flowId, triggerType, idempotencyKey, input, null);
    }

    /**
     * 提交一次执行，可用 {@code graphOverride} 指定本次实际运行的图快照。
     *
     * <p>单节点测试传入完整画布图，执行范围由 {@code idempotencyKey} 里的目标节点推导，
     * 这样日志能画出整张流程图，同时只运行选中节点对应的子图。</p>
     */
    public Execution submit(String flowId, String triggerType, String idempotencyKey,
                            List<Map<String, Object>> input, String graphOverride) {
        Flow flow = flowService.get(flowId);
        String id = IdUtil.prefix("EXEC");
        String now = now();
        Execution e = new Execution(id, flowId, flow.publishedVersion(), triggerType,
                "PENDING", now, null, 0L, null, idempotencyKey);
        // 记录本次实际使用的图：手动运行跑草稿，定时/外部触发跑发布快照。
        // 日志页据此画图，避免新增节点后仍显示旧的发布快照。
        boolean manualRun = "manual".equals(triggerType);
        boolean usePublished = !manualRun && "active".equals(flow.status())
                && flow.publishedGraphJson() != null && !flow.publishedGraphJson().isBlank();
        String graphJson = graphOverride != null ? graphOverride
                : (usePublished ? flow.publishedGraphJson() : flow.graphJson());
        String inputJson = input == null || input.isEmpty() ? null : JsonUtil.stringify(input);
        // 落库由短事务完成。这里不能紧接着入队：submit 可能运行在调用方的事务中
        // （定时触发 fire() 就是 @Transactional），此时 createExecution 只是加入外层事务，
        // 尚未提交；消费者会先于提交读到记录，执行因此永远停在 PENDING。
        // 统一把「入队 + 事件」推迟到当前事务提交之后再执行。
        persistence.createExecution(e, graphJson, inputJson);

        String flowName = flow.name() == null ? flow.id() : flow.name();
        // 日志必须在注册回调之前写：afterCommit 阶段数据库连接仍绑定在线程上，
        // 此时再做 DB 写入会错误地加入正在收尾的事务。
        writeLog(e.id(), null, "INFO", "执行已提交，等待入队，流程：" + flowName);
        TransactionSupport.afterCommit(() -> dispatch(e, flowName));
        return e;
    }

    /**
     * 把已落库的执行投递到队列并广播入队事件。
     *
     * <p>由 {@link #submit} 通过 {@link TransactionSupport#afterCommit} 调用，
     * 因此一定执行在外层事务提交之后；无事务时同步执行。
     * 这里刻意只做内存操作：入队失败时不写库，由调度器的过期 PENDING 兜底统一标记失败，
     * 避免在事务收尾阶段产生不可预期的写入。</p>
     */
    private void dispatch(Execution e, String flowName) {
        String id = e.id();
        try {
            queue.publish(id);
            bus.publish(id, "queued", Map.of("flowName", flowName));
        } catch (RuntimeException ex) {
            log.error("执行入队失败，执行将保持 PENDING 直至兜底清理：{}，原因：{}",
                    id, ex.getMessage());
        }
    }

    /** 从节点发起执行时，目标节点写在幂等键里；执行时据此推导子图范围。 */
    private static final String NODE_TEST_PREFIX = "node-test:";

    /** 从节点发起的执行对外仍算手动执行，内部靠幂等键前缀识别，日志里不再多出一种触发类型。 */
    private static boolean isNodeTest(Execution execution) {
        String key = execution.idempotencyKey();
        return key != null && key.startsWith(NODE_TEST_PREFIX);
    }

    /**
     * 从画布上选中的节点发起一次执行。
     *
     * <p>参考主流工作流平台的调试方式：触发节点跑自己和所有下游；普通节点跑全部上游和自己。
     * 图快照保存完整画布，执行时再按目标节点过滤节点序列，日志页因此能展示整张流程图。
     * 目标节点放在幂等键里随执行记录落库，延时断点恢复后也能还原同一次范围。</p>
     *
     * @param flowId    流程 ID
     * @param nodeId    选中的节点 ID
     * @param graphJson 当前画布图（草稿配置也生效）
     * @param input     测试输入行，可为空
     * @return 已入队的执行记录
     */
    public Execution submitNode(String flowId, String nodeId, String graphJson,
                                List<Map<String, Object>> input) {
        FlowGraph graph;
        try {
            graph = JsonUtil.parse(graphJson, FlowGraph.class);
        } catch (RuntimeException e) {
            throw new ApiException(Codes.VALIDATION, "流程图 JSON 不合法：" + e.getMessage());
        }
        if (graph == null || graph.nodes() == null) {
            throw new ApiException(Codes.VALIDATION, "流程图缺少节点");
        }
        graph.nodes().stream()
                .filter(n -> n != null && nodeId.equals(n.id()))
                .findFirst()
                .orElseThrow(() -> new ApiException(Codes.NOT_FOUND, "节点不存在：" + nodeId));
        return submit(flowId, "manual", NODE_TEST_PREFIX + nodeId,
                input == null ? List.of() : input, graphJson);
    }

    /**
     * 计算单节点执行的节点范围：触发节点向下游扩散，其他节点向上游扩散。
     * 循环回边同样参与扩散，保证选中的节点位于循环体时整段循环都会跑。
     */
    private static Set<String> nodeTestScope(FlowGraph graph, String targetId) {
        GraphNode target = graph.nodes().stream()
                .filter(n -> n != null && targetId.equals(n.id()))
                .findFirst().orElse(null);
        boolean downstream = target != null && "trigger".equals(target.type());
        Map<String, List<String>> adjacent = new HashMap<>();
        for (GraphEdge edge : graph.connections()) {
            if (edge == null || edge.source() == null || edge.target() == null) continue;
            String from = downstream ? edge.source() : edge.target();
            String to = downstream ? edge.target() : edge.source();
            adjacent.computeIfAbsent(from, k -> new ArrayList<>()).add(to);
        }
        Set<String> scope = new LinkedHashSet<>();
        Deque<String> todo = new ArrayDeque<>();
        scope.add(targetId);
        todo.add(targetId);
        while (!todo.isEmpty()) {
            for (String next : adjacent.getOrDefault(todo.poll(), List.of())) {
                if (scope.add(next)) todo.add(next);
            }
        }
        return scope;
    }

    /**
     * 扫描并把已到期的延时断点重新投递到队列。
     *
     * @return 本次恢复的执行数
     */
    @Transactional
    public int resumeDue() {
        List<WaitState> due = executions.dueWaits(LocalDateTime.now().format(TIME_FORMAT));
        List<String> toRepublish = new ArrayList<>();
        // 兜底：进程在「删除断点 → 改回 RUNNING」之间崩溃时，执行会卡在 WAITING
        for (Execution stuck : executions.executions(null, "WAITING", 100)) {
            if (executions.wait(stuck.id()) == null) {
                toRepublish.add(stuck.id());
            }
        }
        for (WaitState wait : due) {
            Execution execution = executions.execution(wait.executionId());
            if (execution == null || "SUCCESS".equals(execution.status())
                    || "FAILED".equals(execution.status())) {
                persistence.deleteWait(wait.executionId());
                continue;
            }
            // 断点由 execute() 读取快照后删除；这里不能提前删，否则执行会从头重跑
            toRepublish.add(wait.executionId());
        }
        // 与 submit 同理：断点删除等写入本轮事务提交后再入队，避免消费者读到未提交状态
        if (!toRepublish.isEmpty()) {
            TransactionSupport.afterCommit(() -> {
                for (String executionId : toRepublish) {
                    republish(executionId);
                }
            });
        }
        return toRepublish.size();
    }

    /** 重新投递失败不能中断整轮恢复，下个调度周期会再试。 */
    private boolean republish(String executionId) {
        try {
            queue.publish(executionId);
            return true;
        } catch (RuntimeException e) {
            log.warn("延时执行重新入队失败：{}，{}", executionId, e.getMessage());
            return false;
        }
    }

    /**
     * 执行指定任务（由队列消费者调用）。
     *
     * <p>这里刻意不把整个执行循环包成一个大事务：节点执行包含 HTTP / 数据库 / LLM 等外部 I/O，
     * 长事务会一直占用数据库连接与写锁。所有数据库写入都通过
     * {@link ExecutionPersistenceService} 的短事务完成，事务边界仍在 Service 层。</p>
     *
     * @param executionId 执行 ID
     */
    public void execute(String executionId) {
        Execution execution = executions.execution(executionId);
        if (execution == null || "SUCCESS".equals(execution.status())
                || "FAILED".equals(execution.status())) {
            return;
        }
        Flow flow = flowsRepo.flow(execution.flowId());
        if (flow == null) {
            markFailed(execution, "流程不存在：" + execution.flowId());
            return;
        }

        WaitState wait = executions.wait(executionId);
        if (wait != null && !"WAITING".equals(execution.status())) {
            // 只有处于等待态的执行才允许从断点恢复，避免重复投递导致重跑
            return;
        }
        if (wait != null && LocalDateTime.parse(wait.waitUntil()).isAfter(LocalDateTime.now())) {
            // 还没到点，队列里这条消息直接丢弃；调度器会在到期后重新投递
            return;
        }

        Map<String, List<Map<String, Object>>> outputs = new HashMap<>();
        Map<String, String> handles = new HashMap<>();
        Map<String, Map<String, List<Map<String, Object>>>> branches = new HashMap<>();
        Map<String, Object> vars;
        long records = 0L;
        int fromIndex = 0;

        if (wait != null) {
            try {
                Map<String, Object> snap = JsonUtil.parse(wait.snapshotJson(), MAP_TYPE);
                outputs = castRowsMap(snap.get("outputs"));
                handles = castStrings(snap.get("handles"));
                branches = castBranches(snap.get("branches"));
                vars = castVars(snap.get("vars"));
                records = ((Number) snap.getOrDefault("records", 0L)).longValue();
                fromIndex = ((Number) snap.getOrDefault("resumeIndex", 0)).intValue();
                // 延时节点是「等一会儿再原样放行」：断点里保存的输入就是它恢复后的输出。
                // 不写回 outputs 的话，下游 collectInput 会认为上游没有产出，拿到空列表。
                List<Map<String, Object>> passed = rows(snap.get("nodeInput"));
                outputs.put(wait.nodeId(), passed);
                persistence.completeNode(executionId, wait.nodeId(),
                        System.currentTimeMillis() - LocalDateTime.parse(wait.createdAt())
                                .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(),
                        previewJson(passed));
                writeLog(executionId, wait.nodeId(), "INFO",
                        "延时结束，原样放行 " + passed.size() + " 条数据给下游节点");
                bus.publish(executionId, "node-success",
                        Map.of("nodeId", wait.nodeId(), "count", passed.size()));
            } catch (Exception e) {
                markFailed(execution, "恢复延时断点失败：" + e.getMessage());
                persistence.deleteWait(executionId);
                return;
            }
            persistence.deleteWait(executionId);
            updateStatus(execution, "RUNNING", null, records);
            writeLog(executionId, null, "INFO", "延时到期，流程恢复执行");
            bus.publish(executionId, "resumed", Map.of("flowId", flow.id()));
        } else {
            updateStatus(execution, "RUNNING", null, 0L);
            writeLog(executionId, null, "INFO", "开始执行流程 " + flow.name());
            bus.publish(executionId, "started", Map.of("flowId", flow.id()));
            vars = loadVariables(flow.projectId());
        }

        try {
            // 优先使用入队时保存的图快照，保证日志展示与真实执行完全一致；
            // 老记录无快照时按原规则：手动运行用草稿，定时/外部触发用发布快照。
            String graphSource = executions.graph(executionId);
            if (graphSource == null || graphSource.isBlank()) {
                boolean manual = "manual".equals(execution.triggerType());
                boolean published = !manual && "active".equals(flow.status())
                        && flow.publishedGraphJson() != null && !flow.publishedGraphJson().isBlank();
                graphSource = published ? flow.publishedGraphJson() : flow.graphJson();
            }
            if (wait != null) {
                // 恢复时优先使用断点里保存的图，避免发布新版本导致断点错位
                Map<String, Object> snap = JsonUtil.parse(wait.snapshotJson(), MAP_TYPE);
                if (snap.get("graphJson") != null) {
                    graphSource = String.valueOf(snap.get("graphJson"));
                }
            }
            FlowGraph graph = JsonUtil.parse(graphSource, FlowGraph.class);
            List<GraphNode> ordered = flowService.topologicalOrder(graph);
            String key = execution.idempotencyKey();
            if (isNodeTest(execution)) {
                String targetId = key.substring(NODE_TEST_PREFIX.length());
                Set<String> scope = nodeTestScope(graph, targetId);
                int total = ordered.size();
                ordered = ordered.stream()
                        .filter(n -> scope.contains(n.id()))
                        .toList();
                writeLog(executionId, null, "INFO", "从节点发起执行：只运行 " + scope.size()
                        + " 个相关节点（完整流程 " + total + " 个节点，日志仍展示整张图）");
                // 延时断点里存的是完整图的下标，裁剪后要按节点 ID 重新定位续跑位置
                if (wait != null) {
                    for (int idx = 0; idx < ordered.size(); idx++) {
                        if (ordered.get(idx).id().equals(wait.nodeId())) {
                            fromIndex = idx + 1;
                            break;
                        }
                    }
                }
            }
            if (fromIndex > ordered.size()) {
                fromIndex = ordered.size();
            }

            // 预先把入边按目标节点分组，避免每个节点都遍历全部连线
            Map<String, List<GraphEdge>> incoming = new HashMap<>();
            for (GraphEdge edge : graph.connections()) {
                incoming.computeIfAbsent(edge.target(), k -> new ArrayList<>()).add(edge);
            }

            List<Map<String, Object>> triggerInput = wait == null ? executions.input(executionId) : List.of();

            int i = fromIndex;
            long[] recordsRef = { records };
            while (i < ordered.size()) {
                GraphNode node = ordered.get(i);
                if ("logic".equals(node.type()) && "loop".equals(node.subtype())) {
                    // Loop 节点：识别循环体（有回边连回本节点的那些节点），逐批驱动。
                    int bodyEnd = findLoopBodyEnd(node.id(), ordered, graph.connections(), i);
                    Map<String, Object> loopConfig = node.config() == null ? Map.of() : node.config();
                    int batchSize = cn.tonglink.connector.LoopExecutor.batchSize(loopConfig);
                    boolean paged = "paged".equals(String.valueOf(loopConfig.getOrDefault("mode", "split")));
                    Map<String, List<Map<String, Object>>> loopBranches = new LinkedHashMap<>();
                    List<Map<String, Object>> doneOutput = new ArrayList<>();
                    GraphNode pagedSource = null;
                    int totalBatches = 0;
                    int offset = 0;
                    int batchIndex = 0;
                    List<Map<String, Object>> all = paged ? List.of()
                            : collectInput(node, incoming, outputs, handles, branches);
                    if (!paged) {
                        totalBatches = (all.size() + batchSize - 1) / batchSize;
                    } else {
                        // 分页读取模式：循环体里必须有数据库查询节点，每轮把 pageSize/pageOffset
                        // 作为它的输入，由 SQL 的 LIMIT/OFFSET 只查一批，而不是先全量读入内存。
                        boolean found = false;
                        for (int j = i + 1; j <= bodyEnd && j < ordered.size(); j++) {
                            GraphNode candidate = ordered.get(j);
                            if ("source".equals(candidate.type())) {
                                pagedSource = candidate;
                                found = true;
                                break;
                            }
                        }
                        if (!found) {
                            throw new IllegalStateException("分页读取模式需要在循环体内放置数据库查询节点");
                        }
                    }
                    while (paged ? true : offset < all.size()) {
                        if (batchIndex >= MAX_LOOP_ROUNDS) {
                            throw new IllegalStateException("循环次数超过 " + MAX_LOOP_ROUNDS
                                    + " 次上限，请增大每批条数或检查回边配置");
                        }
                        List<Map<String, Object>> batch;
                        if (paged) {
                            Map<String, Object> cursor = new LinkedHashMap<>();
                            cursor.put("pageSize", batchSize);
                            cursor.put("pageOffset", offset);
                            cursor.put("__loopBatch", batchIndex);
                            cursor.put("__loopTotal", -1);
                            batch = List.of(cursor);
                        } else {
                            int end = Math.min(offset + batchSize, all.size());
                            batch = cn.tonglink.connector.LoopExecutor.decorate(
                                    cn.tonglink.connector.LoopExecutor.take(all, batchSize, offset, end),
                                    batchIndex, totalBatches);
                        }
                        loopBranches.put("loop", batch);
                        loopBranches.put("done", List.of());
                        branches.put(node.id(), loopBranches);
                        outputs.put(node.id(), batch);
                        writeLog(executionId, node.id(), "INFO", paged
                                ? "分页读取：第 " + (batchIndex + 1) + " 批，offset=" + offset
                                        + "，pageSize=" + batchSize
                                : "循环节点：第 " + (batchIndex + 1) + "/" + totalBatches + " 批，"
                                        + batch.size() + " 条");
                        bus.publish(executionId, "node-success",
                                Map.of("nodeId", node.id(), "count", batch.size()));
                        // 执行循环体（拓扑序中位于 loop 与回边末端之间的节点）
                        for (int j = i + 1; j <= bodyEnd && j < ordered.size(); j++) {
                            GraphNode bodyNode = ordered.get(j);
                            NodeResult r = runNode(executionId, flow, execution, bodyNode, j,
                                    incoming, outputs, handles, branches, triggerInput,
                                    recordsRef, graphSource, vars);
                            if (r.paused()) {
                                return;
                            }
                            // 只汇总真正属于循环体末端（不再被循环体内部消费）的输出
                            if (isLoopBodyTail(bodyNode, i, bodyEnd, ordered, graph.connections())) {
                                doneOutput.addAll(r.output());
                            }
                        }
                        if (paged) {
                            List<Map<String, Object>> fetched = outputs.get(pagedSource.id());
                            int fetchedCount = fetched == null ? 0 : fetched.size();
                            if (fetchedCount == 0) {
                                break;
                            }
                            offset += fetchedCount;
                            batchIndex++;
                            totalBatches = batchIndex;
                            if (fetchedCount < batchSize) {
                                break;
                            }
                        } else {
                            offset = Math.min(offset + batchSize, all.size());
                            batchIndex++;
                        }
                    }
                    loopBranches.put("loop", List.of());
                    loopBranches.put("done", doneOutput);
                    branches.put(node.id(), loopBranches);
                    outputs.put(node.id(), doneOutput);
                    writeLog(executionId, node.id(), "INFO",
                            "循环节点完成，共 " + totalBatches + " 批，汇总 " + doneOutput.size() + " 条");
                    i = bodyEnd + 1;
                    continue;
                }
                NodeResult r = runNode(executionId, flow, execution, node, i,
                        incoming, outputs, handles, branches, triggerInput,
                        recordsRef, graphSource, vars);
                if (r.paused()) {
                    return;
                }
                i++;
            }
            records = recordsRef[0];

            // 状态、汇总日志与流程统计在同一个短事务里完成；
            // 从节点发起的调试执行不污染流程的累计运行统计。
            long successSeq = executions.maxSeq(executionId) + 1;
            persistence.finishExecution(execution, records, flow, !isNodeTest(execution), successSeq);
            bus.publish(executionId, "success", Map.of("records", records));
        } catch (Exception e) {
            String error = e.getMessage() == null ? e.toString() : e.getMessage();
            markFailed(execution, error);
        }
    }

    /** 循环节点最大迭代轮次，防止错误回边导致死循环。 */
    private static final int MAX_LOOP_ROUNDS = 100_000;

    /** 单节点执行结果：是否因延时而暂停，以及节点输出行。 */
    private record NodeResult(boolean paused, List<Map<String, Object>> output) {
    }

    /**
     * 找到 loop 节点循环体的末端在拓扑序中的下标。
     *
     * <p>循环体 = 从 loop 节点的 loop 出口出发、沿正向边可达、且最终有回边连回 loop 的
     * 那一段节点。实现上取「所有连回本 loop 节点的边」的源节点在 ordered 中的最大下标；
     * 若没有回边，则循环体为空（返回 loopIndex），loop 节点退化为一次性透传。</p>
     */
    private int findLoopBodyEnd(String loopId, List<GraphNode> ordered,
                                List<GraphEdge> edges, int loopIndex) {
        Set<String> tailIds = new HashSet<>();
        for (GraphEdge e : edges) {
            if (loopId.equals(e.target()) && !loopId.equals(e.source())) {
                tailIds.add(e.source());
            }
        }
        int end = loopIndex;
        for (int k = loopIndex + 1; k < ordered.size(); k++) {
            if (tailIds.contains(ordered.get(k).id())) {
                end = Math.max(end, k);
            }
        }
        return end;
    }

    /**
     * 判断节点是否是循环体的「末端」：它的输出不再被循环体内其他节点消费。
     * 末端节点的输出会被汇总到 loop 的 done 分支。
     */
    private boolean isLoopBodyTail(GraphNode node, int loopIndex, int bodyEnd,
                                   List<GraphNode> ordered, List<GraphEdge> edges) {
        Set<String> bodyIds = new HashSet<>();
        for (int k = loopIndex + 1; k <= bodyEnd && k < ordered.size(); k++) {
            bodyIds.add(ordered.get(k).id());
        }
        for (GraphEdge e : edges) {
            if (e.source().equals(node.id()) && bodyIds.contains(e.target())) {
                return false;
            }
        }
        return true;
    }

    /**
     * 执行单个节点：维护日志、节点记录、records 统计与延时断点。
     *
     * <p>从原主循环抽取，供普通节点与循环体节点复用。延时暂停时保存断点并返回
     * {@code paused=true}，由调用方决定是否终止本轮执行。</p>
     */
    private NodeResult runNode(String executionId, Flow flow, Execution execution, GraphNode node,
                               int nodeIndex, Map<String, List<GraphEdge>> incoming,
                               Map<String, List<Map<String, Object>>> outputs,
                               Map<String, String> handles,
                               Map<String, Map<String, List<Map<String, Object>>>> branches,
                               List<Map<String, Object>> triggerInput, long[] recordsRef,
                               String graphSource, Map<String, Object> vars) {
        long start = System.currentTimeMillis();
        List<Map<String, Object>> input = collectInput(node, incoming, outputs, handles, branches);
        // 从节点发起执行时，若目标节点拿不到上游数据，就把请求带的测试输入喂给它，方便调试。
        if (input.isEmpty() && isNodeTest(execution)
                && triggerInput != null && !triggerInput.isEmpty()) {
            input = triggerInput;
        }
        String title = node.title() == null ? node.type() : node.title();

        writeLog(executionId, node.id(), "INFO", "节点开始：" + title);
        bus.publish(executionId, "node-start", Map.of("nodeId", node.id(), "title", title));

        try {
            List<Map<String, Object>> output;
            String handle = null;
            List<String> logs = List.of();
            Map<String, List<Map<String, Object>>> nodeBranches = null;

            if ("trigger".equals(node.type()) && !triggerInput.isEmpty()) {
                output = triggerInput;
            } else {
                NodeExecutor executor = executorRegistry.get(node);
                NodeExecutor.ExecResult result = executor.execute(
                        new NodeExecutor.ExecContext(executionId, flow.id(), node, vars),
                        node.config() == null ? Map.of() : node.config(), input);
                output = result.output() == null ? List.of() : result.output();
                handle = result.handle();
                logs = result.logs() == null ? List.of() : result.logs();
                nodeBranches = result.branches();
            }

            outputs.put(node.id(), output);
            if (handle != null) {
                handles.put(node.id(), handle);
            }
            if (nodeBranches != null) {
                branches.put(node.id(), nodeBranches);
            }
            long duration = System.currentTimeMillis() - start;

            persistence.saveNodeRecord(new ExecutionNode(IdUtil.next(), executionId, node.id(),
                    title, node.type(), node.nodeVersion(), "SUCCESS", duration,
                    previewJson(input), previewJson(output), null, 0));
            logs.forEach(line -> writeLog(executionId, node.id(), "INFO", line));
            writeLog(executionId, node.id(), "INFO",
                    "节点完成：" + title + "，输出 " + output.size() + " 条，耗时 " + duration + "ms");
            bus.publish(executionId, "node-success", Map.of("nodeId", node.id(), "count", output.size()));

            if ("source".equals(node.type()) || "output".equals(node.type())) {
                recordsRef[0] += output.size();
            }
            return new NodeResult(false, output);
        } catch (WaitSignal signal) {
            long duration = System.currentTimeMillis() - start;
            persistence.saveNodeRecord(new ExecutionNode(IdUtil.next(), executionId, node.id(),
                    title, node.type(), node.nodeVersion(), "WAITING", duration,
                    previewJson(input), null, signal.getMessage(), 0));
            Map<String, Object> snap = new LinkedHashMap<>();
            snap.put("graphJson", graphSource);
            snap.put("outputs", outputs);
            snap.put("handles", handles);
            snap.put("branches", branches);
            snap.put("vars", vars);
            snap.put("records", recordsRef[0]);
            snap.put("resumeIndex", nodeIndex + 1);
            snap.put("nodeId", node.id());
            snap.put("nodeInput", input);
            LocalDateTime until = LocalDateTime.now().plusNanos(signal.waitMillis() * 1_000_000L);
            String untilText = until.format(TIME_FORMAT);
            persistence.saveWaitState(new WaitState(IdUtil.prefix("WAIT"), executionId,
                    untilText, nodeIndex + 1, JsonUtil.stringify(snap), node.id(), now()));
            updateStatus(execution, "WAITING", null, recordsRef[0]);
            writeLog(executionId, node.id(), "INFO",
                    signal.getMessage() + "，已异步等待至 " + untilText);
            bus.publish(executionId, "waiting", Map.of("nodeId", node.id(), "until", until.toString()));
            return new NodeResult(true, List.of());
        } catch (Exception e) {
            long duration = System.currentTimeMillis() - start;
            String error = e.getMessage() == null ? e.toString() : e.getMessage();
            persistence.saveNodeRecord(new ExecutionNode(IdUtil.next(), executionId, node.id(),
                    title, node.type(), node.nodeVersion(), "FAILED", duration,
                    previewJson(input), null, error, 0));
            if (e instanceof NodeLogException nle) {
                nle.logs().forEach(line -> writeLog(executionId, node.id(), "INFO", line));
            }
            writeLog(executionId, node.id(), "ERROR", "节点失败：" + title + " - " + error);
            bus.publish(executionId, "node-failed", Map.of("nodeId", node.id(), "error", error));
            throw e;
        }
    }

    /**
     * 汇总上游输入。
     *
     * <p>三类连线会被跳过：上游根本没产出（如未执行的分支）、handle 不匹配的连线、
     * 以及条件节点按端口分流后该端口为空的连线。</p>
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> collectInput(
            GraphNode node, Map<String, List<GraphEdge>> incoming,
            Map<String, List<Map<String, Object>>> outputs, Map<String, String> handles,
            Map<String, Map<String, List<Map<String, Object>>>> branches) {
        List<Map<String, Object>> input = new ArrayList<>();
        for (GraphEdge edge : incoming.getOrDefault(node.id(), List.of())) {
            String declared = edge.sourceHandle();
            Map<String, List<Map<String, Object>>> byBranch = branches.get(edge.source());
            if (byBranch != null) {
                // 条件节点：只取该连线声明的端口；未声明时取所有端口
                if (declared != null && !declared.isBlank() && !"out".equals(declared)) {
                    List<Map<String, Object>> branchRows = byBranch.get(declared);
                    if (branchRows != null) {
                        input.addAll(branchRows);
                    }
                } else {
                    byBranch.values().forEach(input::addAll);
                }
                continue;
            }
            List<Map<String, Object>> upstream = outputs.get(edge.source());
            if (upstream == null) {
                continue;
            }
            String actual = handles.get(edge.source());
            boolean branchMismatch = declared != null && !declared.isBlank() && !"out".equals(declared)
                    && actual != null && !declared.equals(actual);
            if (branchMismatch) {
                continue;
            }
            input.addAll(upstream);
        }
        return input;
    }

    /** 加载变量并按项目作用域过滤：全部项目变量 + 当前项目变量，后者覆盖前者。 */
    private Map<String, Object> loadVariables(String projectId) {
        Map<String, Object> global = new LinkedHashMap<>();
        Map<String, Object> project = new LinkedHashMap<>();
        for (Variable v : meta.variables()) {
            String value = v.valueCipher() == null ? "" : v.valueCipher();
            String scope = v.scope() == null ? "" : v.scope();
            boolean isGlobal = scope.isBlank() || "all".equals(scope)
                    || "global".equals(scope) || "__all__".equals(scope);
            if (isGlobal) {
                global.put(v.key(), value);
            } else if (projectId != null && java.util.Arrays.asList(scope.split(",")).contains(projectId)) {
                project.put(v.key(), value);
            }
        }
        Map<String, Object> vars = new LinkedHashMap<>(global);
        vars.putAll(project);
        return vars;
    }

    private void markFailed(Execution execution, String error) {
        long seq = executions.maxSeq(execution.id()) + 1;
        persistence.markFailed(execution, error, seq);
        bus.publish(execution.id(), "failed", Map.of("error", error));
    }

    private void updateStatus(Execution e, String status, String error, long records) {
        persistence.updateExecutionStatus(e, status, error, records);
    }

    /**
     * 写执行日志。
     *
     * <p>序号分配与落库在 {@link ExecutionPersistenceService} 的短事务里完成，
     * 这里只负责把落库结果广播给前端。</p>
     */
    private void writeLog(String executionId, String nodeId, String level, String message) {
        // 先读出序号再进入写事务，避免 SQLite 的事务内锁升级死锁
        long seq = executions.maxSeq(executionId) + 1;
        ExecutionLog entry = persistence.appendLog(executionId, nodeId, level, message, seq);
        bus.publish(executionId, "log", Map.of(
                "seq", entry.seq(), "level", entry.level(), "nodeId", entry.nodeId(),
                "message", entry.message(), "ts", entry.ts()));
    }

    /**
     * 是否存在运行中的执行，供调度器避免任务堆积。
     *
     * <p>只认最近 {@link #runningStaleMs} 内开始的 RUNNING。进程被强制结束时留下的历史
     * RUNNING 记录永远不会自行变成终态，若不加时间过滤，会让该流程之后所有定时触发都被跳过。</p>
     */
    @Transactional(readOnly = true)
    public boolean hasRunning(String flowId) {
        String cutoff = LocalDateTime.now().minus(Duration.ofMillis(runningStaleMs))
                .format(TIME_FORMAT);
        return !executions.runningSince(flowId, cutoff, 1).isEmpty();
    }

    /**
     * 把超过 {@link #runningStaleMs} 仍未结束的 RUNNING 执行标记为 FAILED。
     *
     * <p>由调度器在每轮对齐前调用，避免残留记录一直留在运行中列表里。</p>
     *
     * @return 本次标记失败的记录数
     */
    @Transactional
    public int failStaleRunning() {
        String cutoff = LocalDateTime.now().minus(Duration.ofMillis(runningStaleMs))
                .format(TIME_FORMAT);
        String error = "执行超过 " + (runningStaleMs / 60_000L)
                + " 分钟仍未结束，判定为卡死";
        int cleaned = executions.failStaleRunning(cutoff, error);
        if (cleaned > 0) {
            log.warn("清理 {} 条卡死的执行记录（RUNNING 超过 {} ms）", cleaned, runningStaleMs);
        }
        return cleaned;
    }

    /**
     * 把超过 {@link #runningStaleMs} 仍未离开 PENDING 的执行标记为失败。
     *
     * <p>正常路径下提交后必定入队，PENDING 只会存在极短时间。这里仅作为兜底：
     * 进程在提交后、入队前崩溃，或队列已满/关闭时，记录不会永远停在 PENDING 误导排查。
     * 只清理超过阈值的记录，不会与刚入队、尚未被消费者取走的执行冲突。</p>
     */
    @Transactional
    public int failStalePending() {
        String cutoff = LocalDateTime.now().minus(Duration.ofMillis(runningStaleMs))
                .format(TIME_FORMAT);
        String error = "执行超过 " + (runningStaleMs / 60_000L)
                + " 分钟仍未入队，判定为投递失败";
        int cleaned = executions.failStalePending(cutoff, error);
        if (cleaned > 0) {
            log.warn("清理 {} 条卡在 PENDING 的执行记录（超过 {} ms）", cleaned, runningStaleMs);
        }
        return cleaned;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> castStrings(Object value) {
        if (value == null) {
            return new HashMap<>();
        }
        return JsonUtil.mapper().convertValue(value, STRINGS_TYPE);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<Map<String, Object>>> castRowsMap(Object value) {
        if (value == null) {
            return new HashMap<>();
        }
        return JsonUtil.mapper().convertValue(value, ROWS_MAP_TYPE);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, List<Map<String, Object>>>> castBranches(Object value) {
        if (value == null) {
            return new HashMap<>();
        }
        return JsonUtil.mapper().convertValue(value, BRANCHES_TYPE);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castVars(Object value) {
        return JsonUtil.mapper().convertValue(value, MAP_TYPE);
    }

    private static List<Map<String, Object>> rows(Object value) {
        if (value == null) {
            return List.of();
        }
        List<Map<String, Object>> parsed = JsonUtil.mapper().convertValue(value, ROWS_TYPE);
        return parsed == null ? List.of() : parsed;
    }

    /** 落库用的节点 I/O 序列化：只留预览，完整数据仍在执行内存中流转。 */
    private String previewJson(Object rows) {
        return JsonUtil.stringifyPreview(rows, ioPreviewRows, ioPreviewChars);
    }

    private static String now() {
        return LocalDateTime.now().withNano(0).toString();
    }
}
