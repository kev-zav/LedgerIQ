package com.ledgeriq.importer;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Parses bank CSV exports (Apple Card / Apple Savings from Wallet, and most bank exports).
 * Finds the date, description and amount columns by header name. Pure, no Spring.
 *
 * Output amounts follow LedgerIQ's convention: negative = money leaving the account.
 */
public final class CsvParser {

    public enum AccountKind { DEPOSITORY, CREDIT }

    public record Row(LocalDate date, String description, BigDecimal amount, int occurrence) {}

    public record Result(List<Row> rows, List<String> warnings) {}

    private static final List<DateTimeFormatter> DATE_FORMATS = List.of(
            DateTimeFormatter.ofPattern("M/d/yyyy"),
            DateTimeFormatter.ofPattern("M/d/yy"),
            DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("yyyy/M/d"));

    private CsvParser() {}

    public static Result parse(String csv, AccountKind kind) {
        List<String> warnings = new ArrayList<>();
        List<List<String>> lines = splitCsv(csv);
        if (lines.isEmpty()) {
            return new Result(List.of(), List.of("The file is empty."));
        }
        List<String> header = lines.get(0).stream().map(h -> h.trim().toLowerCase(Locale.ROOT)).toList();
        int dateCol = firstMatch(header, "transaction date", "date", "posted");
        int descCol = firstMatch(header, "description", "merchant", "name", "memo", "payee");
        int amountCol = firstMatch(header, "amount");
        int typeCol = firstMatch(header, "type");
        if (dateCol < 0 || amountCol < 0) {
            return new Result(List.of(), List.of("Couldn't find a date and an amount column in the header: " + header));
        }

        List<Row> rows = new ArrayList<>();
        java.util.Map<String, Integer> seen = new java.util.HashMap<>();
        for (int i = 1; i < lines.size(); i++) {
            List<String> cells = lines.get(i);
            if (cells.size() == 1 && cells.get(0).isBlank()) continue;
            if (cells.size() <= Math.max(dateCol, amountCol)) {
                warnings.add("Skipped line " + (i + 1) + ": not enough columns.");
                continue;
            }
            LocalDate date = parseDate(cells.get(dateCol).trim());
            BigDecimal amount = parseAmount(cells.get(amountCol).trim());
            if (date == null || amount == null) {
                warnings.add("Skipped line " + (i + 1) + ": unreadable date or amount.");
                continue;
            }
            String desc = descCol >= 0 && descCol < cells.size() ? cells.get(descCol).trim() : "";
            String type = typeCol >= 0 && typeCol < cells.size() ? cells.get(typeCol).trim().toLowerCase(Locale.ROOT) : "";
            amount = normalizeSign(amount, kind, type);
            String key = date + "|" + amount.stripTrailingZeros().toPlainString() + "|" + desc.toLowerCase(Locale.ROOT);
            int occurrence = seen.merge(key, 1, Integer::sum);
            rows.add(new Row(date, desc, amount, occurrence));
        }
        return new Result(rows, warnings);
    }

    /** Stable id for de-duplicating re-imports of the same file. */
    public static String externalId(Row r) {
        return "csv:" + r.date() + ":" + r.amount().stripTrailingZeros().toPlainString() + ":"
                + Integer.toHexString(r.description().toLowerCase(Locale.ROOT).hashCode()) + ":" + r.occurrence();
    }

    static BigDecimal normalizeSign(BigDecimal amount, AccountKind kind, String type) {
        BigDecimal abs = amount.abs();
        if (!type.isEmpty()) {
            if (type.contains("withdraw") || type.contains("debit") || type.contains("purchase")
                    || type.contains("transfer out") || type.contains("fee")) {
                return abs.negate();
            }
            if (type.contains("deposit") || type.contains("interest") || type.contains("credit")
                    || type.contains("transfer in") || type.contains("payment") || type.contains("cash back")
                    || type.contains("daily cash") || type.contains("refund")) {
                return abs;
            }
        }
        // Card exports list purchases as positive numbers; from the card's point of view that's money out.
        return kind == AccountKind.CREDIT ? amount.negate() : amount;
    }

    static LocalDate parseDate(String s) {
        for (DateTimeFormatter f : DATE_FORMATS) {
            try {
                return LocalDate.parse(s, f);
            } catch (DateTimeParseException ignored) {
                // try next
            }
        }
        return null;
    }

    static BigDecimal parseAmount(String s) {
        if (s.isEmpty()) return null;
        boolean negative = s.startsWith("(") && s.endsWith(")") || s.startsWith("-") || s.startsWith("−");
        String cleaned = s.replaceAll("[^0-9.]", "");
        if (cleaned.isEmpty()) return null;
        try {
            BigDecimal v = new BigDecimal(cleaned);
            return negative ? v.negate() : v;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int firstMatch(List<String> header, String... names) {
        for (String n : names) {
            for (int i = 0; i < header.size(); i++) {
                if (header.get(i).equals(n)) return i;
            }
        }
        for (String n : names) {
            for (int i = 0; i < header.size(); i++) {
                if (header.get(i).contains(n)) return i;
            }
        }
        return -1;
    }

    /** RFC 4180 CSV splitting: quoted fields, escaped quotes, CRLF or LF. */
    static List<List<String>> splitCsv(String csv) {
        List<List<String>> out = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        String s = csv.startsWith("\uFEFF") ? csv.substring(1) : csv;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < s.length() && s.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    cell.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                row.add(cell.toString());
                cell.setLength(0);
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < s.length() && s.charAt(i + 1) == '\n') i++;
                row.add(cell.toString());
                cell.setLength(0);
                out.add(row);
                row = new ArrayList<>();
            } else {
                cell.append(c);
            }
        }
        if (cell.length() > 0 || !row.isEmpty()) {
            row.add(cell.toString());
            out.add(row);
        }
        return out;
    }
}
