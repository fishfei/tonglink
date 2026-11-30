/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.execution;

import cn.tonglink.common.Result;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 执行日志保留策略接口：查看、修改保留天数，手动触发清理。 */
@RestController
public class RetentionController {

    private final RetentionService service;

    public RetentionController(RetentionService service) {
        this.service = service;
    }

    /** 查看保留策略与待清理预览。 */
    @GetMapping("/api/v1/retention")
    public Result<Map<String, Object>> settings() {
        return Result.ok(service.overview());
    }

    /** 修改保留天数（1~3650），保存后立即对下次清理生效。 */
    @PutMapping("/api/v1/retention")
    public Result<Map<String, Object>> save(@RequestBody Map<String, Object> body) {
        Object raw = body.get("days");
        int days = raw == null ? 7 : Integer.parseInt(String.valueOf(raw));
        service.saveDays(days);
        return Result.ok(service.overview());
    }

    /** 手动立即清理一次。 */
    @PostMapping("/api/v1/retention/clean")
    public Result<Map<String, Object>> clean() {
        return Result.ok(service.clean());
    }
}
