/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.common;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 事务提交后再执行副作用的工具。
 *
 * <p>参考主流工作流引擎的「先落库提交、再投递执行」约定：DB 记录必须 committed 之后，
 * 队列消费者才可能看到它。若在当前事务里直接入队，消费者会读到未提交或不存在的数据，
 * 导致执行永远停在 PENDING。</p>
 *
 * <p><b>重要约束：</b>Spring 的 {@code afterCommit} 回调执行时，事务同步仍处于激活状态、
 * 数据库连接仍绑定在线程上（只是数据已经提交）。因此回调里只允许做纯内存操作
 * （入队、注册 timer、广播事件），<b>不要执行任何数据库写入</b>——那种写入会错误地
 * 加入正在收尾的事务，提交行为不确定。需要写库的动作请放在注册回调之前。</p>
 *
 * <p>有事务时注册 {@code afterCommit} 回调；无事务（如手工触发的入口）时立即执行，
 * 使调用方无需关心自身是否处于事务中。若回调内部再次调用本方法（嵌套入队/注册），
 * 内层动作立即执行：Spring 只对回调注册时的快照进行触发，嵌套注册的回调会被静默丢弃。</p>
 */
public final class TransactionSupport {

    private static final ThreadLocal<Boolean> IN_CALLBACK = ThreadLocal.withInitial(() -> false);

    private TransactionSupport() {
    }

    /**
     * 在当前事务提交成功后执行动作；当前没有事务则立即执行。
     *
     * @param action 提交后要执行的副作用（入队、注册 timer 等纯内存操作）
     */
    public static void afterCommit(Runnable action) {
        // 嵌套注册立即执行：Spring 只触发回调注册时的快照，回调内新注册的不会被执行。
        if (IN_CALLBACK.get() || !TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                IN_CALLBACK.set(true);
                try {
                    action.run();
                } finally {
                    IN_CALLBACK.remove();
                }
            }
        });
    }
}
