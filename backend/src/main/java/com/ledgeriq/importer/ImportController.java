package com.ledgeriq.importer;

import com.ledgeriq.accounts.AccountService;
import com.ledgeriq.planning.PlanningMath;
import com.ledgeriq.web.ApiException;
import com.ledgeriq.web.Db;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * CSV import for accounts Plaid can't reach (Apple Savings, Apple Card). Accepts a multipart "file"
 * field or the raw CSV as the request body, so an iOS Shortcut can post a Wallet export directly.
 * Re-importing the same file is safe: rows already seen are skipped.
 */
@RestController
public class ImportController {

    private final JdbcTemplate jdbc;
    private final AccountService accounts;

    public ImportController(JdbcTemplate jdbc, AccountService accounts) {
        this.jdbc = jdbc;
        this.accounts = accounts;
    }

    public record ImportResult(long batchId, int rows, int added, int duplicates, int estimatesConfirmed,
                               List<String> warnings) {}

    @PostMapping(value = "/api/import/{accountId}", consumes = "multipart/form-data")
    @Transactional
    public ImportResult importFile(@PathVariable long accountId, @RequestParam("file") MultipartFile file,
                                   HttpServletRequest req) throws IOException {
        return run(Db.userId(req), accountId, new String(file.getBytes(), StandardCharsets.UTF_8), file.getOriginalFilename());
    }

    @PostMapping(value = "/api/import/{accountId}", consumes = {"text/csv", "text/plain", "application/octet-stream",
            "text/comma-separated-values"})
    @Transactional
    public ImportResult importBody(@PathVariable long accountId, @RequestBody byte[] body,
                                   @RequestParam(required = false) String fileName, HttpServletRequest req) {
        return run(Db.userId(req), accountId, new String(body, StandardCharsets.UTF_8), fileName);
    }

    ImportResult run(long userId, long accountId, String csv, String fileName) {
        AccountService.Account account = accounts.get(userId, accountId);
        if ("PLAID".equals(account.source())) {
            throw ApiException.badRequest("This account is linked through Plaid; its transactions arrive automatically.");
        }
        CsvParser.AccountKind kind = "CREDIT".equals(account.type()) ? CsvParser.AccountKind.CREDIT : CsvParser.AccountKind.DEPOSITORY;
        CsvParser.Result parsed = CsvParser.parse(csv, kind);
        if (parsed.rows().isEmpty()) {
            throw ApiException.badRequest(parsed.warnings().isEmpty() ? "No transactions found in the file."
                    : String.join(" ", parsed.warnings()));
        }
        Long batch = jdbc.queryForObject("INSERT INTO import_batch (account_id, file_name) VALUES (?, ?) RETURNING id",
                Long.class, accountId, fileName);
        int added = 0;
        List<PlanningMath.Dated> newRows = new ArrayList<>();
        for (CsvParser.Row r : parsed.rows()) {
            List<Long> ids = jdbc.queryForList("""
                    INSERT INTO txn (user_id, account_id, external_id, source, import_batch_id, posted_date, amount, raw_description)
                    VALUES (?, ?, ?, 'FILE_IMPORT', ?, ?, ?, ?) ON CONFLICT (account_id, external_id) DO NOTHING RETURNING id
                    """, Long.class, userId, accountId, CsvParser.externalId(r), batch, r.date(), r.amount(), r.description());
            if (!ids.isEmpty()) {
                added++;
                newRows.add(new PlanningMath.Dated(ids.get(0), r.date(), r.amount()));
            }
        }

        // Real rows replace the estimates that were copied from transfers seen in linked accounts.
        List<PlanningMath.Dated> mirrors = jdbc.query(
                "SELECT id, posted_date, amount FROM txn WHERE account_id = ? AND source = 'MIRROR'",
                (rs, i) -> new PlanningMath.Dated(rs.getLong("id"), Db.date(rs, "posted_date"), rs.getBigDecimal("amount")),
                accountId);
        Map<Long, Long> matched = PlanningMath.matchMirrors(newRows, mirrors);
        for (Long mirrorId : matched.values()) {
            jdbc.update("DELETE FROM txn WHERE id = ?", mirrorId);
        }

        int dup = parsed.rows().size() - added;
        jdbc.update("UPDATE import_batch SET rows_total = ?, rows_new = ?, rows_duplicate = ?, mirrors_replaced = ? WHERE id = ?",
                parsed.rows().size(), added, dup, matched.size(), batch);
        accounts.recomputeManualBalance(accountId);
        jdbc.update("UPDATE alert SET resolved_at = now() WHERE user_id = ? AND dedupe_key LIKE ?",
                userId, "import:" + accountId + ":%");
        return new ImportResult(batch, parsed.rows().size(), added, dup, matched.size(), parsed.warnings());
    }
}
