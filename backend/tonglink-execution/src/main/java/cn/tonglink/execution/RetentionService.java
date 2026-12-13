/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.execution;

import cn.tonglink.repository.RetentionRepository;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 执行日志保留服务：每天凌晨定时清理超过保留期的执行数据。
 *
 * <p>清理按 {@code start_time} 截断，只删已经结束的历史执行；删除是幂等的（重复执行第二次删 0 条），
 * 因此多实例同时调度也不会互相干扰。时区固定 Asia/Shanghai，与流程定时触发保持一致。</p>
 */
@Service
public class RetentionService {

    private static final Logger log = LoggerFactory.getLogger(RetentionService.class);

    /** 每天凌晨 3 点清理一次，避开业务高峰。 */
    static final String CLEAN_CRON = "0 0 3 * * ?";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final RetentionRepository repo;

    /**
     * 自身代理：定时任务入口若直接调用 {@link #clean()} 属于类内自调用，会绕过事务代理；
     * 通过代理调用才能让清理真正跑在事务里，异常时整批回滚，不留半删的孤儿记录。
     */
    @Autowired
    @Lazy
    private RetentionService self;

    private volatile LocalDateTime lastCleanAt;
    private volatile Map<String, Object> lastResult;

    public RetentionService(RetentionRepository repo) {
        this.repo = repo;
    }

    /**
     * 每天凌晨 3 点自动清理。
     *
     * <p>本方法刻意不加事务：入口只负责「吞异常、跳过本轮」，如果事务开在这里，
     * catch 会把异常吃掉导致 Spring 误判成功而提交部分删除。事务边界放在
     * {@link #clean()} 上，并通过代理调用，失败时整批回滚后再由这里记录日志。</p>
     */
    @Scheduled(cron = CLEAN_CRON, zone = "Asia/Shanghai")
    public void scheduledClean() {
        try {
            Map<String, Object> result = proxy().clean();
            log.info("定时清理执行日志完成：{}", result);
        } catch (Exception e) {
            // 数据库短暂不可用只跳过本轮，次日再试，不影响业务
            log.warn("定时清理执行日志跳过：{}", e.getMessage());
        }
    }

    /** Spring 环境走代理以启用事务；测试里手工 new 的实例回退到自身。 */
    private RetentionService proxy() {
        return self == null ? this : self;
    }

    /** 立即执行一次清理，返回各表删除条数。 */
    @Transactional
    public Map<String, Object> clean() {
        int days = repo.days();
        String cutoff = LocalDateTime.now(ZONE).minusDays(days).withNano(0).toString();
        Map<String, Object> deleted = repo.deleteBefore(cutoff);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("days", days);
        result.put("cutoff", cutoff);
        result.put("deleted", deleted);
        result.put("executions", deleted.getOrDefault("executions", 0));
        result.put("metrics", deleted.getOrDefault("metrics", 0));
        lastCleanAt = LocalDateTime.now(ZONE).withNano(0);
        lastResult = result;
        return result;
    }

    /** 预览：按当前保留天数，将要清理的执行/指标数量，以及数据时间范围。 */
    @Transactional(readOnly = true)
    public Map<String, Object> overview() {
        int days = repo.days();
        String cutoff = LocalDateTime.now(ZONE).minusDays(days).withNano(0).toString();
        Map<String, Object> result = new LinkedHashMap<>(repo.view());
        result.put("cutoff", cutoff);
        result.put("pending", repo.countBefore(cutoff));
        result.put("range", repo.executionRange());
        result.put("cron", CLEAN_CRON);
        result.put("lastCleanAt", lastCleanAt == null ? null : lastCleanAt.toString());
        result.put("nextCleanAt", nextRun().toString());
        result.put("lastResult", lastResult);
        return result;
    }

    /** 下一次定时清理时间。 */
    private LocalDateTime nextRun() {
        return CronExpression.parse(CLEAN_CRON).next(LocalDateTime.now(ZONE));
    }

    /** 保存保留天数。 */
    @Transactional
    public int saveDays(int days) {
        return repo.saveDays(days);
    }
}
