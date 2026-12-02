package com.dbboys.ui.dialog;

import java.util.concurrent.CancellationException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 服务层 (completed,total) 进度回调 → Task 进度/消息的统一适配：
 * total&gt;0 时按 progressPattern 显示确定进度，否则显示不确定进度；
 * 已取消（cancelled 判定）时抛 {@link CancellationException}。
 * <p>
 * Task.updateProgress/updateMessage 是 protected，只能由 Task 子类内部调用，
 * 因此由调用方传入更新 lambda（典型用法见 TreeDdlViewHandler/DatabaseDdlExportHandler）。
 */
public final class ExportProgressSupport {

    private ExportProgressSupport() {
    }

    public static BiConsumer<Long, Long> bind(BooleanSupplier cancelled,
                                              BiConsumer<Long, Long> progressUpdater,
                                              Consumer<String> messageUpdater,
                                              String progressPattern, String indeterminateMessage) {
        return (completed, total) -> {
            if (cancelled != null && cancelled.getAsBoolean()) {
                throw new CancellationException("Export cancelled");
            }
            if (total != null && total > 0) {
                long safeCompleted = Math.min(completed, total);
                progressUpdater.accept(safeCompleted, total);
                messageUpdater.accept(progressPattern.formatted(safeCompleted, total));
            } else {
                progressUpdater.accept(-1L, 1L);
                messageUpdater.accept(indeterminateMessage);
            }
        };
    }
}
