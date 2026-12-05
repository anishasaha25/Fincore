package com.fincore.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fincore.PostgresIntegrationTest;
import com.fincore.TestData;
import com.fincore.common.Actor;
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
class ApiSecurityTest extends PostgresIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired TestData data;
    @Autowired PaymentService payments;

    private static final String PASSWORD = "correct-horse-battery";

    private String register() throws Exception {
        String email = "it-" + UUID.randomUUID() + "@test.local";
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\",\"fullName\":\"Asha Rao\"}"))
                .andExpect(status().isCreated());
        return email;
    }

    private JsonNode login(String email, String password) throws Exception {
        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(body);
    }

    private String token() throws Exception {
        return "Bearer " + login(register(), PASSWORD).get("accessToken").asText();
    }

    private long openAccount(String bearer) throws Exception {
        String body = mvc.perform(post("/api/accounts").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"SAVINGS\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.number").value(org.hamcrest.Matchers.matchesPattern("^FC\\d{10}$")))
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(body).get("id").asLong();
    }

    @Test
    @DisplayName("No token: 401 as RFC 9457 problem+json")
    void unauthenticated() throws Exception {
        mvc.perform(get("/api/accounts"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("https://fincore.dev/problems/unauthorized"));
    }

    @Test
    @DisplayName("Object-level authorization: another customer's account is 404, not 403")
    void cannotReadOthersAccount() throws Exception {
        long mine = openAccount(token());
        mvc.perform(get("/api/accounts/" + mine).header("Authorization", token()))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("Customers cannot call admin endpoints")
    void rbac() throws Exception {
        mvc.perform(post("/api/admin/accounts/1/deposits").header("Authorization", token())
                        .header("Idempotency-Key", "abcdefgh1").contentType(MediaType.APPLICATION_JSON).content("{\"amount\":\"10.00\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/audit-logs").header("Authorization", token()))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Transfer over HTTP: key required, retry replays with Idempotent-Replayed: true")
    void transferOverHttp() throws Exception {
        String bearer = token();
        long a = openAccount(bearer);
        long b = openAccount(bearer);
        Actor admin = data.customer("ADMIN");
        payments.deposit(admin, "fund-" + UUID.randomUUID(), a, new BigDecimal("500.00"), "seed");

        String body = "{\"fromAccountId\":" + a + ",\"toAccountId\":" + b + ",\"amount\":\"125.50\"}";
        mvc.perform(post("/api/transfers").header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("https://fincore.dev/problems/idempotency-key-required"));

        mvc.perform(post("/api/transfers").header("Authorization", bearer).header("Idempotency-Key", "http-key-0001")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "false"))
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.amount").value(125.50));

        mvc.perform(post("/api/transfers").header("Authorization", bearer).header("Idempotency-Key", "http-key-0001")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"));

        mvc.perform(get("/api/accounts/" + a).header("Authorization", bearer))
                .andExpect(jsonPath("$.balance").value(374.50));
    }

    @Test
    @DisplayName("Floating-point precision beyond paise is rejected, not rounded")
    void rejectsSubPaise() throws Exception {
        String bearer = token();
        long a = openAccount(bearer);
        long b = openAccount(bearer);
        mvc.perform(post("/api/transfers").header("Authorization", bearer).header("Idempotency-Key", "prec-key-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromAccountId\":" + a + ",\"toAccountId\":" + b + ",\"amount\":\"0.001\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Five wrong passwords lock the account; even the right password is then refused")
    void lockout() throws Exception {
        String email = register();
        for (int i = 0; i < 5; i++) {
            assertThat(login(email, "wrong-password-xx").get("status").asInt()).isEqualTo(401);
        }
        assertThat(login(email, PASSWORD).get("status").asInt()).isEqualTo(401);
    }

    @Test
    @DisplayName("Refresh tokens rotate; replaying a rotated token revokes the family")
    void refreshRotation() throws Exception {
        String email = register();
        String r1 = login(email, PASSWORD).get("refreshToken").asText();
        String r2 = refresh(r1).get("refreshToken").asText();
        assertThat(r2).isNotEqualTo(r1);
        assertThat(refresh(r1).get("status").asInt()).as("reuse of rotated token").isEqualTo(401);
        assertThat(refresh(r2).get("status").asInt()).as("family revoked after reuse").isEqualTo(401);
    }

    private JsonNode refresh(String token) throws Exception {
        return mapper.readTree(mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + token + "\"}")).andReturn().getResponse().getContentAsString());
    }
}
