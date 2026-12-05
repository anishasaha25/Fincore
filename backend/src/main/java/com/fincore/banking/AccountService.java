package com.fincore.banking;

import com.fincore.common.Actor;
import com.fincore.common.ApiException;
import com.fincore.common.AuditLog;
import com.fincore.banking.AccountRepository.Account;
import com.fincore.banking.AccountRepository.Limits;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountService {
    private final AccountRepository accounts;
    private final BankingProperties props;
    private final AuditLog audit;

    public AccountService(AccountRepository accounts, BankingProperties props, AuditLog audit) {
        this.accounts = accounts;
        this.props = props;
        this.audit = audit;
    }

    @Transactional
    public Account open(Actor actor, String kind) {
        if (!"SAVINGS".equals(kind) && !"CURRENT".equals(kind)) {
            throw ApiException.badRequest("invalid-account-kind", "kind must be SAVINGS or CURRENT");
        }
        Account a = accounts.insert(actor.id(), kind, "INR");
        audit.record(actor, "ACCOUNT.OPEN", "account", Long.toString(a.id()), null, a);
        return a;
    }

    /** Object-level authorization: a customer only ever sees their own accounts (404, not 403, to avoid enumeration). */
    public Account owned(Actor actor, long accountId) {
        return accounts.find(accountId)
                .filter(a -> a.customerId() == actor.id() || actor.isAdmin() || "AUDITOR".equals(actor.role()))
                .filter(a -> !a.isSystem() || actor.isAdmin())
                .orElseThrow(() -> ApiException.notFound("Account"));
    }

    public List<Account> list(Actor actor) {
        return accounts.byCustomer(actor.id());
    }

    public Limits limits(long accountId) {
        return accounts.limits(accountId).orElse(new Limits(props.defaultDailyLimit(), props.defaultPerTxnLimit()));
    }

    @Transactional
    public Limits updateLimits(Actor actor, long accountId, BigDecimal daily, BigDecimal perTxn) {
        Account a = owned(actor, accountId);
        if (perTxn.compareTo(daily) > 0) {
            throw ApiException.unprocessable("invalid-limits", "Per-transaction limit cannot exceed the daily limit");
        }
        Limits before = limits(a.id());
        Limits after = new Limits(daily, perTxn);
        accounts.upsertLimits(a.id(), after);
        audit.record(actor, "ACCOUNT.LIMITS_UPDATE", "account", Long.toString(a.id()), before, after);
        return after;
    }
}
