package com.dbboys.remote;

/**
 * Wraps a failure of one wizard install/uninstall step with the step number
 * and its display name, so the wizard can show only "which step failed" while
 * the full cause (with remote diagnostics) stays in the log.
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
}
