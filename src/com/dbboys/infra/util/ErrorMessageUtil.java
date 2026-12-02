package com.dbboys.infra.util;

/** 后台任务错误弹窗正文的展示格式。 */
public final class ErrorMessageUtil {
    public static final int MAX_DIALOG_MESSAGE_LENGTH = 100;

    private ErrorMessageUtil() {
    }

    /** 保留前 100 个 Unicode 字符；超长时追加三个点。 */
    public static String truncateForDialog(String message) {
        if (message == null || message.isEmpty()) {
            return message == null ? "" : message;
        }
        int codePointCount = message.codePointCount(0, message.length());
        if (codePointCount <= MAX_DIALOG_MESSAGE_LENGTH) {
            return message;
        }
        int end = message.offsetByCodePoints(0, MAX_DIALOG_MESSAGE_LENGTH);
        return message.substring(0, end) + "...";
    }
}
