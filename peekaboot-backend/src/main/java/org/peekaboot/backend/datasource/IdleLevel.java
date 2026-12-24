package org.peekaboot.backend.datasource;

/** How close a pool is to making a borrower wait. One that is set to keep few idle connections is not low for that. */
public enum IdleLevel {
    OK,
    LOW,
    EXHAUSTED;

    static IdleLevel of(int idle, int active, int waiting, int total, int max, int minimumIdle) {
        if (waiting > 0 || (idle == 0 && total >= max)) {
            return EXHAUSTED;
        }
        // Hikari keeps the maximum where the minimum is unset or higher
        int kept = minimumIdle < 0 ? max : Math.min(minimumIdle, max);
        int available = idle + max - total;
        if (idle >= kept && (active == 0 || available >= 2)) {
            return OK;
        }
        return idle <= 1 ? LOW : OK;
    }
}
