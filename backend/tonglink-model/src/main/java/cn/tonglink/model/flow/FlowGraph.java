/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.model.flow;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;

/**
 * 流程图：前后端与节点插件共享的契约。
 *
 * <p>直接对应前端 {@code graphPayload()} 的结构。使用 record 而非 Map 的好处是
 * 环检测、拓扑排序等逻辑有明确的字段可依，不必到处强转。</p>
 *
 * <p>{@code notes} 是纯展示用的便签，与 {@code nodes} 分开存放：便签不参与连线、
 * 环检测、拓扑排序和执行，也不会触发「未安装节点」校验。</p>
 *
 * @param schemaVersion 契约版本，用于未来兼容升级
 * @param id            流程 ID（导入时会被重写）
 * @param name          流程名称
 * @param projectId     所属项目
 * @param settings      流程级设置：并发、超时、重叠策略
 * @param nodes         可执行节点列表
 * @param connections   连线列表
 * @param notes         画布便签列表
 */
public record FlowGraph(int schemaVersion, String id, String name, String projectId,
                        Map<String, Object> settings, List<GraphNode> nodes,
                        List<GraphEdge> connections, List<GraphNote> notes) {

    /**
     * 显式标注 Jackson 构造器：新旧构造器并存时避免 Jackson 在多个构造器之间产生歧义。
     * 老流程 JSON 没有 notes 字段，反序列化得到 null 后在下方归为空列表。
     */
    @JsonCreator
    public FlowGraph(
            @JsonProperty("schemaVersion") int schemaVersion,
            @JsonProperty("id") String id,
            @JsonProperty("name") String name,
            @JsonProperty("projectId") String projectId,
            @JsonProperty("settings") Map<String, Object> settings,
            @JsonProperty("nodes") List<GraphNode> nodes,
            @JsonProperty("connections") List<GraphEdge> connections,
            @JsonProperty("notes") List<GraphNote> notes) {
        if (settings == null) {
            settings = Map.of();
        }
        if (nodes == null) {
            nodes = List.of();
        }
        if (connections == null) {
            connections = List.of();
        }
        if (notes == null) {
            notes = List.of();
        }
        this.schemaVersion = schemaVersion;
        this.id = id;
        this.name = name;
        this.projectId = projectId;
        this.settings = settings;
        this.nodes = nodes;
        this.connections = connections;
        this.notes = notes;
    }

    /** 兼容旧调用方：不传便签时创建空便签列表。 */
    public FlowGraph(int schemaVersion, String id, String name, String projectId,
                     Map<String, Object> settings, List<GraphNode> nodes,
                     List<GraphEdge> connections) {
        this(schemaVersion, id, name, projectId, settings, nodes, connections, List.of());
    }
}
