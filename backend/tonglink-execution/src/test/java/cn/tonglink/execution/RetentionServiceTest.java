/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.tonglink.repository.RetentionRepository;
import java.lang.reflect.Field;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

/**
 * 定时清理的事务边界回归测试。
 *
 * <p>核心约束：入口 {@code scheduledClean} 不能带事务注解（异常要在事务外被吞掉），
 * 且必须通过代理调用 {@code clean}，否则自调用会让事务失效、异常被吞后部分删除被提交。</p>
 */
class RetentionServiceTest {

    private RetentionRepository repo;
    private RetentionService service;
    private RetentionService proxy;

    @BeforeEach
    void setUp() throws Exception {
        repo = mock(RetentionRepository.class);
        service = new RetentionService(repo);
        // 手工 new 的实例没有 Spring 注入的代理，用 Mockito 桩替代以验证「经代理调用」
        proxy = mock(RetentionService.class);
        Field self = RetentionService.class.getDeclaredField("self");
        self.setAccessible(true);
        self.set(service, proxy);
    }

    /** 入口方法本身不能带 @Transactional：否则异常被内部 catch 吞掉会导致部分提交。 */
    @Test
    void 入口方法不带事务注解() throws Exception {
        assertThat(RetentionService.class.getMethod("scheduledClean")
                .isAnnotationPresent(Transactional.class)).isFalse();
        assertThat(RetentionService.class.getMethod("clean", new Class<?>[0])
                .isAnnotationPresent(Transactional.class)).isTrue();
    }

    /** 正常路径：通过代理调用 clean，而不是类内自调用。 */
    @Test
    void 定时清理通过代理调用实际清理() {
        when(proxy.clean()).thenReturn(Map.of("executions", 3));

        service.scheduledClean();

        verify(proxy).clean();
    }

    /** 清理失败时异常在事务外被吞掉，跳过本轮且不向外抛出。 */
    @Test
    void 清理失败时跳过本轮而不抛出() {
        doThrow(new RuntimeException("db down")).when(proxy).clean();

        service.scheduledClean();
    }
}
