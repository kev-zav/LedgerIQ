package com.ledgeriq.transactions;

import com.ledgeriq.web.ApiException;
import com.ledgeriq.web.Db;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class TransactionController {

    private final TransactionService txns;

    public TransactionController(TransactionService txns) {
        this.txns = txns;
    }

    public record AllocateRequest(List<TransactionService.Allocation> allocations) {}

    public record NotesRequest(String notes) {}

    public record ManualTxn(Long accountId, LocalDate date, BigDecimal amount, String description) {}

    @GetMapping("/api/transactions")
    public List<TransactionService.Txn> list(@RequestParam(required = false) Long accountId,
                                             @RequestParam(required = false) LocalDate from,
                                             @RequestParam(required = false) LocalDate to,
                                             @RequestParam(required = false) String q,
                                             @RequestParam(defaultValue = "false") boolean uncategorized,
                                             @RequestParam(defaultValue = "100") int limit,
                                             @RequestParam(defaultValue = "0") int offset,
                                             HttpServletRequest req) {
        return txns.list(Db.userId(req), new TransactionService.Query(accountId, from, to, q, uncategorized, limit, offset));
    }

    /** Put the transaction into one envelope (one allocation) or split it (several). Empty list clears it. */
    @PutMapping("/api/transactions/{id}/allocations")
    public Map<String, Boolean> allocate(@PathVariable long id, @RequestBody AllocateRequest body, HttpServletRequest req) {
        txns.allocate(Db.userId(req), id, body.allocations() == null ? List.of() : body.allocations());
        return Map.of("ok", true);
    }

    @PostMapping("/api/transactions/{id}/transfer")
    public Map<String, Boolean> transfer(@PathVariable long id, HttpServletRequest req) {
        txns.markTransfer(Db.userId(req), id);
        return Map.of("ok", true);
    }

    @PutMapping("/api/transactions/{id}/notes")
    public Map<String, Boolean> notes(@PathVariable long id, @RequestBody NotesRequest body, HttpServletRequest req) {
        txns.setNotes(Db.userId(req), id, body.notes());
        return Map.of("ok", true);
    }

    @PostMapping("/api/transactions")
    public Map<String, Long> create(@RequestBody ManualTxn body, HttpServletRequest req) {
        if (body.accountId() == null || body.date() == null || body.amount() == null) {
            throw ApiException.badRequest("Account, date and amount are required.");
        }
        return Map.of("id", txns.createManual(Db.userId(req), body.accountId(), body.date(), body.amount(), body.description()));
    }

    @DeleteMapping("/api/transactions/{id}")
    public Map<String, Boolean> delete(@PathVariable long id, HttpServletRequest req) {
        txns.deleteManual(Db.userId(req), id);
        return Map.of("ok", true);
    }
}
