/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.security;

import cn.tonglink.common.Result;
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
 * 变量接口。
 *
 * <p>事务与数据访问统一在 {@link VariableService}，Controller 只做 HTTP 转发。</p>
 */
@RestController
@RequestMapping("/api/v1")
public class ConfigController {

    private final VariableService service;

    public ConfigController(VariableService service) {
        this.service = service;
    }

    /** 变量列表，值原样返回明文。 */
    @GetMapping("/variables")
    public Result<List<Map<String, Object>>> variables() {
        return Result.ok(service.list());
    }

    /** 新建变量。 */
    @PostMapping("/variables")
    public Result<Map<String, Object>> createVariable(@RequestBody Map<String, Object> body) {
        return Result.ok(service.create(body));
    }

    /** 更新变量；请求体中不带 value 才表示保持原值，带空串表示显式清空。 */
    @PutMapping("/variables/{id}")
    public Result<Map<String, Object>> updateVariable(@PathVariable String id,
                                                      @RequestBody Map<String, Object> body) {
        return Result.ok(service.update(id, body));
    }

    /** 删除变量。 */
    @DeleteMapping("/variables/{id}")
    public Result<Void> deleteVariable(@PathVariable String id) {
        service.delete(id);
        return Result.ok();
    }
}
