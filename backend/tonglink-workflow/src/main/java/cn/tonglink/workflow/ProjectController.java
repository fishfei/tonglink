/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.workflow;

import cn.tonglink.common.Result;
import cn.tonglink.model.entity.Project;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 项目管理接口。
 *
 * <p>列表额外返回 {@code flowCount}，前端顶栏下拉可直接显示「项目名（N 个流程）」，
 * 避免为每个项目再发一次查询。业务逻辑与事务统一在 {@link ProjectService}。</p>
 */
@RestController
@RequestMapping("/api/v1/projects")
public class ProjectController {

    private final ProjectService service;

    public ProjectController(ProjectService service) {
        this.service = service;
    }

    /** 项目列表（含流程数）。 */
    @GetMapping
    public Result<List<Map<String, Object>>> list() {
        return Result.ok(service.list());
    }

    /** 新建项目。 */
    @PostMapping
    public Result<Project> create(@RequestBody Map<String, Object> body) {
        return Result.ok(service.create(body));
    }

    /** 更新项目。 */
    @PutMapping("/{id}")
    public Result<Project> update(@PathVariable String id, @RequestBody Map<String, Object> body) {
        return Result.ok(service.update(id, body));
    }

    /** 删除项目：项目下仍有流程时由 Service 抛出 409。 */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable String id) {
        service.delete(id);
        return Result.ok();
    }
}
