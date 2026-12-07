/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.model.flow;

import java.util.Map;

/**
 * 画布上的便签（sticky note），用于在流程旁边记录说明、注意事项、操作步骤。
 *
 * <p>便签独立于 {@link GraphNode} 存放，不参与连线、校验、拓扑排序与执行。
 * 这样即使便签内容与流程逻辑无关，也不会把「至少需要一个可执行节点」之类的校验搞乱。
 * {@code content} 保存用户原始 Markdown，由前端渲染；后端只负责原样存取。</p>
 *
 * @param id       便签 ID
 * @param position 画布坐标 {@code {x, y}}
 * @param content  Markdown 原文
 * @param color    配色标识：yellow / green / blue / pink / purple / gray
 * @param width    画布宽度（px）
 * @param height   画布高度（px）
 */
public record GraphNote(String id, Map<String, Object> position, String content,
                        String color, int width, int height) {

    /** 缺省值集中归一，旧版本流程缺少这些字段时也能正常显示。 */
    public GraphNote {
        if (content == null) {
            content = "";
        }
        if (color == null || color.isBlank()) {
            color = "yellow";
        }
        if (width <= 0) {
            width = 160;
        }
        if (height <= 0) {
            height = 100;
        }
    }
}
