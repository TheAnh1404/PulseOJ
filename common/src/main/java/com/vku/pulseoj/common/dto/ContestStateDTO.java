package com.vku.pulseoj.common.dto;

import java.io.Serializable;

/**
 * Snapshot of the active contest window, server clock, and submission lock state.
 */
public class ContestStateDTO implements Serializable {
    private static final long serialVersionUID = 1L;

    private String contestTitle;
    private long serverTimeMs;
    private Long contestStartTimeMs;
    private Long contestEndTimeMs;
    private boolean submissionsLocked;
    private String status = "RUNNING";
    private long remainingMs;

    public ContestStateDTO() {
        this.serverTimeMs = System.currentTimeMillis();
    }

    public ContestStateDTO(String contestTitle, long serverTimeMs, Long contestStartTimeMs,
                           Long contestEndTimeMs, boolean submissionsLocked, String status, long remainingMs) {
        this.contestTitle = contestTitle;
        this.serverTimeMs = serverTimeMs;
        this.contestStartTimeMs = contestStartTimeMs;
        this.contestEndTimeMs = contestEndTimeMs;
        this.submissionsLocked = submissionsLocked;
        this.status = status;
        this.remainingMs = remainingMs;
    }

    public String getContestTitle() {
        return contestTitle;
    }

    public void setContestTitle(String contestTitle) {
        this.contestTitle = contestTitle;
    }

    public long getServerTimeMs() {
        return serverTimeMs;
    }

    public void setServerTimeMs(long serverTimeMs) {
        this.serverTimeMs = serverTimeMs;
    }

    public Long getContestStartTimeMs() {
        return contestStartTimeMs;
    }

    public void setContestStartTimeMs(Long contestStartTimeMs) {
        this.contestStartTimeMs = contestStartTimeMs;
    }

    public Long getContestEndTimeMs() {
        return contestEndTimeMs;
    }

    public void setContestEndTimeMs(Long contestEndTimeMs) {
        this.contestEndTimeMs = contestEndTimeMs;
    }

    public boolean isSubmissionsLocked() {
        return submissionsLocked;
    }

    public void setSubmissionsLocked(boolean submissionsLocked) {
        this.submissionsLocked = submissionsLocked;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public long getRemainingMs() {
        return remainingMs;
    }

    public void setRemainingMs(long remainingMs) {
        this.remainingMs = remainingMs;
    }

    /**
     * Checks whether submissions are allowed at the given epoch timestamp (ms).
     */
    public boolean isSubmissionAllowedAt(long nowMs) {
        if (submissionsLocked) {
            return false;
        }
        if (contestStartTimeMs != null && nowMs < contestStartTimeMs) {
            return false;
        }
        if (contestEndTimeMs != null && nowMs >= contestEndTimeMs) {
            return false;
        }
        if (contestStartTimeMs == null && contestEndTimeMs == null
                && status != null && !"RUNNING".equals(status)) {
            return false;
        }
        return true;
    }
}
