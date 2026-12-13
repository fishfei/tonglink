/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.execution;

import cn.tonglink.common.Result;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 数据看板接口：KPI 汇总、执行趋势、各流程采集量。
 *
 * <p>聚合逻辑与事务边界都在 {@link DashboardService}，本类只做 HTTP 参数转发。</p>
 */
@RestController
@RequestMapping("/api/v1/dashboard")
public class DashboardController {

    private final DashboardService service;

    public DashboardController(DashboardService service) {
        this.service = service;
    }

    /** KPI 汇总：流程总数、运行中数量、累计采集量、成功率、即将执行的流程。 */
    @GetMapping("/summary")
    public Result<Map<String, Object>> summary() {
        return Result.ok(service.summary());
    }

    /**
     * 执行趋势。
     *
     * @param range 24h / 7d / 30d，分别按小时聚合
     * @return 每个时间桶的总执行次数与成功次数
     */
    @GetMapping("/trend")
    public Result<List<Map<String, Object>>> trend(@RequestParam(defaultValue = "24h") String range) {
        return Result.ok(service.trend(range));
    }

    /** 各流程采集量与成功率，用于看板表格与柱状图。 */
    @GetMapping("/flow-stats")
    public Result<List<Map<String, Object>>> flowStats() {
        return Result.ok(service.flowStats());
    }
}
