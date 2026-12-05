package com.fincore.admin;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fincore.PostgresIntegrationTest;
import com.fincore.TestData;
import com.fincore.common.Actor;
import com.fincore.identity.TokenService;
import com.fincore.payments.PaymentService;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
class RefundAndRbacTest extends PostgresIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired TestData data;
    @Autowired TokenService tokens;
    @Autowired PaymentService payments;

    private String bearer(Actor a) { return "Bearer " + tokens.issue(a.id(), a.role()).accessToken(); }

    @Test
    @DisplayName("Customer disputes a transfer, admin approves, money comes back by reversal")
    void refundWorkflow() throws Exception {
        Actor a = data.customer("CUSTOMER"), admin = data.customer("ADMIN");
        long from = data.fundedAccount(a, "1000.00"), to = data.account(a);
        var o = payments.transfer(a, "r-" + UUID.randomUUID(), new PaymentService.TransferCommand(from, to, new BigDecimal("300.00"), null));
        String txn = o.body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");

        String body = mvc.perform(post("/api/transfers/" + txn + "/refund-requests").header("Authorization", bearer(a))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"sent to the wrong account\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn().getResponse().getContentAsString();
        String id = body.replaceAll(".*\"id\":(\\d+).*", "$1");

        mvc.perform(post("/api/transfers/" + txn + "/refund-requests").header("Authorization", bearer(a))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"again\"}"))
                .andExpect(status().isConflict());

        mvc.perform(post("/api/admin/refunds/" + id + "/approve").header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"note\":\"verified\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));
        org.assertj.core.api.Assertions.assertThat(data.balance(from)).isEqualByComparingTo("1000.00");
    }

    @Test
    @DisplayName("Auditor can read the operations console but cannot change anything")
    void auditorIsReadOnly() throws Exception {
        Actor auditor = data.customer("AUDITOR"), c = data.customer("CUSTOMER");
        mvc.perform(get("/api/admin/overview").header("Authorization", bearer(auditor))).andExpect(status().isOk());
        mvc.perform(get("/api/admin/transactions").header("Authorization", bearer(auditor))).andExpect(status().isOk());
        mvc.perform(get("/api/admin/fraud/flags").header("Authorization", bearer(auditor))).andExpect(status().isOk());
        mvc.perform(post("/api/admin/customers/" + c.id() + "/status").header("Authorization", bearer(auditor))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"SUSPENDED\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Suspended customer cannot move money")
    void suspendedCannotTransfer() throws Exception {
        Actor admin = data.customer("ADMIN"), c = data.customer("CUSTOMER");
        long from = data.fundedAccount(c, "100.00"), to = data.account(c);
        mvc.perform(post("/api/admin/customers/" + c.id() + "/status").header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"SUSPENDED\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/transfers").header("Authorization", bearer(c)).header("Idempotency-Key", "susp-key-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromAccountId\":" + from + ",\"toAccountId\":" + to + ",\"amount\":\"10.00\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("https://fincore.dev/problems/customer-suspended"));
    }
}
