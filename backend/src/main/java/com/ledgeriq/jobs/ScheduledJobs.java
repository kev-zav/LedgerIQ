package com.ledgeriq.jobs;

import com.ledgeriq.accounts.AccountService;
import com.ledgeriq.loans.LoanService;
import com.ledgeriq.plaid.PlaidService;
import com.ledgeriq.planning.PlanningService;
import java.time.Clock;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Background work. Times are in America/Chicago. */
@Component
public class ScheduledJobs {

    private static final Logger log = LoggerFactory.getLogger(ScheduledJobs.class);

    private final PlaidService plaid;
    private final LoanService loans;
    private final AccountService accounts;
    private final PlanningService planning;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public ScheduledJobs(PlaidService plaid, LoanService loans, AccountService accounts, PlanningService planning,
                         JdbcTemplate jdbc, Clock clock) {
        this.plaid = plaid;
        this.loans = loans;
        this.accounts = accounts;
        this.planning = planning;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Backup for webhooks: pull from every bank every 6 hours. */
    @Scheduled(cron = "0 15 */6 * * *", zone = "${ledgeriq.timezone}")
    public void syncBanks() {
        plaid.syncAll();
    }

    /** Nightly: interest, snapshots for net worth history, recurring detection, alerts. */
    @Scheduled(cron = "0 45 3 * * *", zone = "${ledgeriq.timezone}")
    public void nightly() {
        LocalDate today = LocalDate.now(clock);
        run("loan interest", () -> loans.accrueAll(today));
        run("balance snapshots", () -> accounts.snapshotAll(today));
        for (Long userId : jdbc.queryForList("SELECT id FROM app_user", Long.class)) {
            run("recurring detection", () -> planning.detectRecurring(userId));
            run("alerts", () -> planning.runAlertChecks(userId));
        }
    }

    private void run(String name, Runnable job) {
        try {
            job.run();
        } catch (RuntimeException e) {
            log.error("Scheduled job '{}' failed", name, e);
        }
    }
}
