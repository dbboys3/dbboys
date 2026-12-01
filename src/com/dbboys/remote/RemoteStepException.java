package com.dbboys.remote;

/**
 * Wraps a failure of one wizard install/uninstall step with the step number
 * and its display name. The wizard shows the short cause message directly when
 * it is brief ({@link #shortCauseMessage(int)}), otherwise only "which step
 * failed" while the full cause (with remote diagnostics) stays in the log.
 */
public class RemoteStepException extends Exception {
    private final int stepNo;
    private final String stepName;

    public RemoteStepException(int stepNo, String stepName, Throwable cause) {
        super("Step " + stepNo + " (" + stepName + ") failed: " + (cause == null ? "" : cause.getMessage()), cause);
        this.stepNo = stepNo;
        this.stepName = stepName;
    }

    public int stepNo() {
        return stepNo;
    }

    public String stepName() {
        return stepName;
    }

    /**
     * Returns the cause's message when it is short enough to show in the wizard
     * dialog (fewer than {@code maxLength} characters), otherwise {@code null}.
     */
    public String shortCauseMessage(int maxLength) {
        Throwable cause = getCause();
        String message = cause == null ? null : cause.getMessage();
        if (message == null || message.isBlank() || message.length() >= maxLength) {
            return null;
        }
        return message;
    }
}
