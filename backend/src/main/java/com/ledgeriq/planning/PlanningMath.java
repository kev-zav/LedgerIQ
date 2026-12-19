package com.ledgeriq.planning;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Recurring-charge detection, cash-flow forecasting, paycheck grouping and mirror matching. Pure. */
public final class PlanningMath {

    private PlanningMath() {}

    // ------------------------------------------------------------------ merchant keys

    /** "SPOTIFY USA 8774" -> "spotify usa"; "APPLE.COM/BILL 866-712-7753" -> "apple com bill". */
    public static String merchantKey(String merchant, String description) {
        String base = merchant != null && !merchant.isBlank() ? merchant : description == null ? "" : description;
        String cleaned = base.toLowerCase(Locale.ROOT).replaceAll("[^a-z ]", " ").replaceAll("\\s+", " ").trim();
        String[] words = cleaned.split(" ");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(3, words.length); i++) {
            if (words[i].length() < 2) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(words[i]);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ recurring

    public record Txn(long accountId, LocalDate date, BigDecimal amount, String merchantKey, String displayName) {}

    public enum Frequency { WEEKLY, BIWEEKLY, MONTHLY }

    public record Series(long accountId, String merchantKey, String displayName, BigDecimal expectedAmount,
                         Frequency frequency, LocalDate lastSeen, LocalDate nextExpected, boolean income) {}

    /**
     * Groups transactions by account + merchant and keeps groups with at least 3 occurrences whose
     * gaps match a weekly, biweekly or monthly rhythm and whose amounts stay within 15% of the median.
     */
    public static List<Series> detectRecurring(List<Txn> txns) {
        Map<String, List<Txn>> groups = new HashMap<>();
        for (Txn t : txns) {
            if (t.merchantKey() == null || t.merchantKey().isBlank()) continue;
            groups.computeIfAbsent(t.accountId() + "|" + t.merchantKey(), k -> new ArrayList<>()).add(t);
        }
        List<Series> out = new ArrayList<>();
        for (List<Txn> g : groups.values()) {
            if (g.size() < 3) continue;
            g.sort(Comparator.comparing(Txn::date));
            List<Long> gaps = new ArrayList<>();
            for (int i = 1; i < g.size(); i++) {
                gaps.add(ChronoUnit.DAYS.between(g.get(i - 1).date(), g.get(i).date()));
            }
            long medianGap = median(gaps);
            Frequency f;
            if (medianGap >= 5 && medianGap <= 9) f = Frequency.WEEKLY;
            else if (medianGap >= 12 && medianGap <= 16) f = Frequency.BIWEEKLY;
            else if (medianGap >= 27 && medianGap <= 34) f = Frequency.MONTHLY;
            else continue;
            long tolerance = f == Frequency.MONTHLY ? 4 : 2;
            long consistent = gaps.stream().filter(x -> Math.abs(x - medianGap) <= tolerance).count();
            if (consistent < gaps.size() - 1) continue;

            List<BigDecimal> amounts = g.stream().map(Txn::amount).sorted().toList();
            BigDecimal med = amounts.get(amounts.size() / 2);
            BigDecimal limit = med.abs().multiply(new BigDecimal("0.15"));
            long close = amounts.stream().filter(a -> a.subtract(med).abs().compareTo(limit) <= 0).count();
            if (close < amounts.size() - 1) continue;

            Txn last = g.get(g.size() - 1);
            LocalDate next = switch (f) {
                case WEEKLY -> last.date().plusWeeks(1);
                case BIWEEKLY -> last.date().plusWeeks(2);
                case MONTHLY -> last.date().plusMonths(1);
            };
            out.add(new Series(last.accountId(), last.merchantKey(), last.displayName(),
                    med.setScale(2, RoundingMode.HALF_UP), f, last.date(), next, med.signum() > 0));
        }
        out.sort(Comparator.comparing(Series::nextExpected));
        return out;
    }

    private static long median(List<Long> xs) {
        List<Long> s = new ArrayList<>(xs);
        s.sort(Long::compare);
        return s.get(s.size() / 2);
    }

    /** Rolls a series forward until its next date is on or after {@code from}. */
    public static LocalDate nextOnOrAfter(LocalDate next, Frequency f, LocalDate from) {
        LocalDate d = next;
        while (d.isBefore(from)) {
            d = switch (f) {
                case WEEKLY -> d.plusWeeks(1);
                case BIWEEKLY -> d.plusWeeks(2);
                case MONTHLY -> d.plusMonths(1);
            };
        }
        return d;
    }

    // ------------------------------------------------------------------ forecast

    public record Event(LocalDate date, BigDecimal amount, String label) {}

    public record Point(LocalDate date, BigDecimal balance) {}

    public record Forecast(List<Point> points, Point low, List<Event> events) {}

    /** Day-by-day projected balance from {@code start} for {@code days} days (start day included). */
    public static Forecast forecast(BigDecimal startBalance, LocalDate start, int days, List<Event> events) {
        List<Event> sorted = new ArrayList<>(events);
        sorted.removeIf(e -> e.date().isBefore(start) || !e.date().isBefore(start.plusDays(days)));
        sorted.sort(Comparator.comparing(Event::date));
        List<Point> points = new ArrayList<>();
        BigDecimal bal = startBalance;
        int idx = 0;
        Point low = null;
        for (int i = 0; i < days; i++) {
            LocalDate d = start.plusDays(i);
            while (idx < sorted.size() && sorted.get(idx).date().equals(d)) {
                bal = bal.add(sorted.get(idx).amount());
                idx++;
            }
            Point p = new Point(d, bal.setScale(2, RoundingMode.HALF_UP));
            points.add(p);
            if (low == null || p.balance().compareTo(low.balance()) < 0) low = p;
        }
        return new Forecast(points, low, sorted);
    }

    /** The next date (on or after {@code from}) that falls on {@code dueDay}, clamped to short months. */
    public static LocalDate nextDueDate(int dueDay, LocalDate from) {
        LocalDate candidate = from.withDayOfMonth(Math.min(dueDay, from.lengthOfMonth()));
        if (candidate.isBefore(from)) {
            LocalDate nm = from.plusMonths(1);
            candidate = nm.withDayOfMonth(Math.min(dueDay, nm.lengthOfMonth()));
        }
        return candidate;
    }

    // ------------------------------------------------------------------ mirrors

    /** Case-insensitive match of every word of the pattern ("apple savings" matches "APPLE GS SAVINGS"). */
    public static boolean mirrorMatches(String pattern, String description) {
        if (pattern == null || pattern.isBlank() || description == null) return false;
        String d = description.toLowerCase(Locale.ROOT);
        for (String w : pattern.toLowerCase(Locale.ROOT).trim().split("\\s+")) {
            if (!d.contains(w)) return false;
        }
        return true;
    }

    public record Dated(long id, LocalDate date, BigDecimal amount) {}

    /**
     * Pairs imported rows with estimated mirror rows they replace: same amount, dates within 5 days,
     * each mirror used once, closest date first. Returns importedId -> mirrorId.
     */
    public static Map<Long, Long> matchMirrors(List<Dated> imported, List<Dated> mirrors) {
        Map<Long, Long> out = new HashMap<>();
        java.util.Set<Long> used = new java.util.HashSet<>();
        for (Dated imp : imported) {
            Dated best = null;
            long bestGap = Long.MAX_VALUE;
            for (Dated m : mirrors) {
                if (used.contains(m.id()) || m.amount().compareTo(imp.amount()) != 0) continue;
                long gap = Math.abs(ChronoUnit.DAYS.between(m.date(), imp.date()));
                if (gap <= 5 && gap < bestGap) {
                    best = m;
                    bestGap = gap;
                }
            }
            if (best != null) {
                used.add(best.id());
                out.put(imp.id(), best.id());
            }
        }
        return out;
    }
}
