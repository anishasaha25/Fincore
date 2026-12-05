package com.fincore.banking;

import com.fincore.common.Actor;
import com.fincore.common.ApiException;
import com.fincore.common.AuditLog;
import com.fincore.identity.Principals;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Beneficiaries")
@RestController
@RequestMapping("/api/beneficiaries")
public class BeneficiaryController {
    public record AddRequest(@NotBlank @Pattern(regexp = "^FC\\d{10}$") String accountNumber,
                             @NotBlank @Size(max = 60) String nickname) {}
    /** Account number is masked in responses; only the last four digits are shown. */
    public record BeneficiaryView(long id, long accountId, String accountNumberMasked, String nickname, OffsetDateTime createdAt) {}

    private final JdbcClient jdbc;
    private final AccountRepository accounts;
    private final AuditLog audit;

    public BeneficiaryController(JdbcClient jdbc, AccountRepository accounts, AuditLog audit) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.audit = audit;
    }

    @GetMapping
    public List<BeneficiaryView> list(@AuthenticationPrincipal Jwt jwt) {
        return jdbc.sql("""
                SELECT b.id, b.account_id, '••••' || right(a.number, 4) AS account_number_masked, b.nickname, b.created_at
                FROM beneficiaries b JOIN accounts a ON a.id = b.account_id
                WHERE b.customer_id = :c ORDER BY b.id
                """).param("c", Principals.actor(jwt).id()).query(BeneficiaryView.class).list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public BeneficiaryView add(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody AddRequest r) {
        Actor actor = Principals.actor(jwt);
        var target = accounts.findByNumber(r.accountNumber()).filter(AccountRepository.Account::isActive)
                .orElseThrow(() -> ApiException.notFound("Account"));
        if (target.customerId() == actor.id()) {
            throw ApiException.unprocessable("own-account", "Your own accounts do not need to be added as beneficiaries");
        }
        try {
            BeneficiaryView v = jdbc.sql("""
                    INSERT INTO beneficiaries (customer_id, account_id, nickname) VALUES (:c, :a, :n)
                    RETURNING id, account_id, :masked AS account_number_masked, nickname, created_at
                    """)
                    .param("c", actor.id()).param("a", target.id()).param("n", r.nickname().trim())
                    .param("masked", "••••" + target.number().substring(target.number().length() - 4))
                    .query(BeneficiaryView.class).single();
            audit.record(actor, "BENEFICIARY.ADD", "beneficiary", Long.toString(v.id()), null, v);
            return v;
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("beneficiary-exists", "Beneficiary already added");
        }
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void remove(@AuthenticationPrincipal Jwt jwt, @PathVariable long id) {
        Actor actor = Principals.actor(jwt);
        int n = jdbc.sql("DELETE FROM beneficiaries WHERE id = :id AND customer_id = :c")
                .param("id", id).param("c", actor.id()).update();
        if (n == 0) throw ApiException.notFound("Beneficiary");
        audit.record(actor, "BENEFICIARY.REMOVE", "beneficiary", Long.toString(id), null, null);
    }
}
