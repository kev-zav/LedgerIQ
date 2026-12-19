package com.ledgeriq.goals;

import com.ledgeriq.web.ApiException;
import com.ledgeriq.web.Db;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Savings goals as virtual slices of one account (e.g. Apple Savings holds Emergency fund + Car + Trip).
 * The slices can't add up to more than the account's balance.
 */
@RestController
public class GoalController {

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public GoalController(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public record GoalInput(String name, BigDecimal targetAmount, LocalDate targetDate, Long accountId) {}

    public record AllocateRequest(BigDecimal amount) {}

    public record Goal(long id, String name, long accountId, BigDecimal targetAmount, LocalDate targetDate,
                       BigDecimal allocated, BigDecimal remaining, int percent, BigDecimal monthlyNeeded,
                       Boolean onPace, int sortOrder) {}

    public record AccountSlice(long accountId, String accountName, BigDecimal balance, BigDecimal allocated,
                               BigDecimal unallocated) {}

    public record Goals(List<AccountSlice> accounts, List<Goal> goals) {}

    @GetMapping("/api/goals")
    public Goals list(HttpServletRequest req) {
        long userId = Db.userId(req);
        LocalDate today = LocalDate.now(clock);
        List<Goal> goals = jdbc.query("SELECT * FROM goal WHERE user_id = ? AND archived_at IS NULL ORDER BY sort_order, id",
                (rs, i) -> {
                    BigDecimal target = rs.getBigDecimal("target_amount");
                    BigDecimal allocated = rs.getBigDecimal("allocated");
                    LocalDate date = Db.date(rs, "target_date");
                    OffsetDateTime created = Db.ts(rs, "created_at");
                    return new Goal(rs.getLong("id"), rs.getString("name"), rs.getLong("account_id"), Db.money(target), date,
                            Db.money(allocated), Db.money(target.subtract(allocated).max(BigDecimal.ZERO)),
                            percent(allocated, target), Db.money(monthlyNeeded(target, allocated, date, today)),
                            onPace(target, allocated, created == null ? today : created.toLocalDate(), date, today),
                            rs.getInt("sort_order"));
                }, userId);
        List<AccountSlice> accounts = jdbc.query("""
                SELECT a.id, COALESCE(a.display_name, a.name) AS name, COALESCE(a.current_balance, 0) AS balance,
                       COALESCE((SELECT sum(allocated) FROM goal g WHERE g.account_id = a.id AND g.archived_at IS NULL), 0) AS allocated
                FROM account a WHERE a.user_id = ? AND a.archived_at IS NULL
                  AND (a.type = 'DEPOSITORY' OR EXISTS (SELECT 1 FROM goal g WHERE g.account_id = a.id AND g.archived_at IS NULL))
                ORDER BY (SELECT count(*) FROM goal g WHERE g.account_id = a.id) DESC, a.id
                """, (rs, i) -> new AccountSlice(rs.getLong("id"), rs.getString("name"), Db.money(rs, "balance"),
                Db.money(rs, "allocated"), Db.money(rs.getBigDecimal("balance").subtract(rs.getBigDecimal("allocated")))), userId);
        return new Goals(accounts, goals);
    }

    @PostMapping("/api/goals")
    public Goals create(@RequestBody GoalInput in, HttpServletRequest req) {
        long userId = Db.userId(req);
        validate(in);
        if (in.accountId() == null) throw ApiException.badRequest("Choose which account holds this goal.");
        Integer owns = jdbc.queryForObject("SELECT count(*) FROM account WHERE id = ? AND user_id = ?", Integer.class,
                in.accountId(), userId);
        if (owns == null || owns == 0) throw ApiException.notFound("Account");
        jdbc.update("""
                INSERT INTO goal (user_id, name, target_amount, target_date, account_id, sort_order)
                VALUES (?, ?, ?, ?, ?, (SELECT COALESCE(max(sort_order), 0) + 1 FROM goal WHERE user_id = ?))
                """, userId, in.name().trim(), in.targetAmount(), in.targetDate(), in.accountId(), userId);
        return list(req);
    }

    @PatchMapping("/api/goals/{id}")
    public Goals update(@PathVariable long id, @RequestBody GoalInput in, HttpServletRequest req) {
        long userId = Db.userId(req);
        goal(userId, id);
        if (in.name() != null && !in.name().isBlank()) jdbc.update("UPDATE goal SET name = ? WHERE id = ?", in.name().trim(), id);
        if (in.targetAmount() != null) {
            if (in.targetAmount().signum() <= 0) throw ApiException.badRequest("The target must be more than $0.");
            jdbc.update("UPDATE goal SET target_amount = ? WHERE id = ?", in.targetAmount(), id);
        }
        if (in.targetDate() != null) jdbc.update("UPDATE goal SET target_date = ? WHERE id = ?", in.targetDate(), id);
        return list(req);
    }

    /** Put money toward a goal (positive) or take it back (negative), within the account's unallocated balance. */
    @PostMapping("/api/goals/{id}/allocate")
    @Transactional
    public Goals allocate(@PathVariable long id, @RequestBody AllocateRequest body, HttpServletRequest req) {
        long userId = Db.userId(req);
        Map<String, Object> g = goal(userId, id);
        BigDecimal amount = body.amount() == null ? BigDecimal.ZERO : body.amount();
        BigDecimal allocated = (BigDecimal) g.get("allocated");
        if (allocated.add(amount).signum() < 0) {
            throw ApiException.badRequest("Only $" + Db.money(allocated) + " is set aside for this goal.");
        }
        long accountId = ((Number) g.get("account_id")).longValue();
        BigDecimal free = jdbc.queryForObject("""
                SELECT COALESCE(a.current_balance, 0) - COALESCE((SELECT sum(allocated) FROM goal
                    WHERE account_id = a.id AND archived_at IS NULL), 0) FROM account a WHERE a.id = ?
                """, BigDecimal.class, accountId);
        if (amount.compareTo(free.add(new BigDecimal("0.005"))) > 0) {
            throw ApiException.badRequest("Only $" + Db.money(free.max(BigDecimal.ZERO)) + " in this account isn't set aside yet.");
        }
        jdbc.update("UPDATE goal SET allocated = allocated + ? WHERE id = ?", amount, id);
        return list(req);
    }

    /** Archiving releases the goal's money back to the account's unallocated balance. */
    @PostMapping("/api/goals/{id}/archive")
    public Goals archive(@PathVariable long id, HttpServletRequest req) {
        goal(Db.userId(req), id);
        jdbc.update("UPDATE goal SET archived_at = now(), allocated = 0 WHERE id = ?", id);
        return list(req);
    }

    // ------------------------------------------------------------------ math (package-visible for tests)

    static int percent(BigDecimal allocated, BigDecimal target) {
        if (target.signum() <= 0) return 0;
        return allocated.multiply(BigDecimal.valueOf(100)).divide(target, 0, RoundingMode.DOWN).min(BigDecimal.valueOf(100)).intValue();
    }

    /** What to put in each month from now on to reach the target by its date (whole months, at least one). */
    static BigDecimal monthlyNeeded(BigDecimal target, BigDecimal allocated, LocalDate targetDate, LocalDate today) {
        BigDecimal left = target.subtract(allocated);
        if (targetDate == null || left.signum() <= 0) return BigDecimal.ZERO;
        long months = Math.max(1, ChronoUnit.MONTHS.between(today.withDayOfMonth(1), targetDate.withDayOfMonth(1)));
        return left.divide(BigDecimal.valueOf(months), 2, RoundingMode.UP);
    }

    /** On pace if at least the straight-line share of the target is set aside for the time that has passed. */
    static Boolean onPace(BigDecimal target, BigDecimal allocated, LocalDate start, LocalDate targetDate, LocalDate today) {
        if (targetDate == null) return null;
        if (allocated.compareTo(target) >= 0) return true;
        long total = ChronoUnit.DAYS.between(start, targetDate);
        if (total <= 0 || !today.isBefore(targetDate)) return false;
        long elapsed = Math.max(0, ChronoUnit.DAYS.between(start, today));
        BigDecimal expected = target.multiply(BigDecimal.valueOf(elapsed)).divide(BigDecimal.valueOf(total), 2, RoundingMode.DOWN);
        return allocated.compareTo(expected) >= 0;
    }

    private Map<String, Object> goal(long userId, long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM goal WHERE id = ? AND user_id = ? AND archived_at IS NULL", id, userId);
        if (rows.isEmpty()) throw ApiException.notFound("Goal");
        return rows.get(0);
    }

    private static void validate(GoalInput in) {
        if (in.name() == null || in.name().isBlank()) throw ApiException.badRequest("Give the goal a name.");
        if (in.targetAmount() == null || in.targetAmount().signum() <= 0) throw ApiException.badRequest("Set a target above $0.");
    }
}
