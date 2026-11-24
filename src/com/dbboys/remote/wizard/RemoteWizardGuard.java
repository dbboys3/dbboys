package com.dbboys.remote.wizard;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 安装/卸载向导的全局占用锁：两个向导均以静态状态实现，同一时间只允许打开
 * 一个安装或卸载面板；面板关闭（onHidden）时释放。
 */
final class RemoteWizardGuard {
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);

    private RemoteWizardGuard() {
    }

    static boolean tryAcquire() {
        return RUNNING.compareAndSet(false, true);
    }

    static void release() {
        RUNNING.set(false);
    }
}
