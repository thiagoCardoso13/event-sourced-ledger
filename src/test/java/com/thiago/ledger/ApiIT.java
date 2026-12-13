package com.thiago.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@AutoConfigureMockMvc
class ApiIT extends IntegrationTest {

    @Autowired MockMvcTester http;

    @Test
    void commandsThenQueries() {
        UUID id = UUID.randomUUID();
        UUID other = account(0);
        assertThat(post("/accounts", "{\"accountId\":\"%s\",\"owner\":\"Ana\",\"overdraftLimit\":0}".formatted(id)))
                .hasStatus(201);
        assertThat(post("/accounts/" + id + "/deposits", "{\"amount\":900}")).hasStatus(201);
        assertThat(post("/accounts/" + id + "/withdrawals", "{\"amount\":100}")).hasStatus(201);
        MvcTestResult transfer = post("/transfers",
                "{\"from\":\"%s\",\"to\":\"%s\",\"amount\":800}".formatted(id, other));
        assertThat(transfer).hasStatus(201);
        assertThat(post("/accounts/" + id + "/closure", "")).hasStatus(201);

        long position = db.sql("SELECT max(global_seq) FROM events").query(Long.class).single();
        assertThat(get("/accounts/" + id + "?minPosition=" + position)).hasStatus(503);
        project();
        assertThat(get("/accounts/" + id + "?minPosition=" + position)).hasStatusOk()
                .bodyJson().extractingPath("$.closed").isEqualTo(true);
        assertThat(get("/accounts/" + id + "/statement")).bodyJson().extractingPath("$.length()").isEqualTo(3);
        assertThat(get("/accounts/" + id + "/events")).bodyJson().extractingPath("$[4].type").isEqualTo("Closed");
        assertThat(get("/accounts/" + id + "/versions/2")).bodyJson().extractingPath("$.balance").isEqualTo(900);
        assertThat(get("/admin/audit")).bodyJson().extractingPath("$.consistent").isEqualTo(true);
        assertThat(get("/admin/stats")).hasStatusOk();
        assertThat(http.post().uri("/admin/projections/rebuild")).hasStatusOk();
    }

    @Test
    void errorsAreProblemDetails() {
        UUID id = account(10);
        assertThat(post("/accounts/" + id + "/withdrawals", "{\"amount\":11}")).hasStatus(422);
        assertThat(post("/accounts/" + id + "/deposits", "{\"amount\":-1}")).hasStatus(400);
        assertThat(post("/accounts/" + UUID.randomUUID() + "/deposits", "{\"amount\":1}")).hasStatus(404);
        assertThat(post("/accounts", "{\"accountId\":\"%s\",\"owner\":\"Ana\",\"overdraftLimit\":0}".formatted(id)))
                .hasStatus(409);
        assertThat(http.post().uri("/accounts/" + id + "/deposits").contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":1}")).hasStatus(400);
        assertThat(get("/accounts/" + UUID.randomUUID())).hasStatus(404);
        assertThat(get("/accounts/" + UUID.randomUUID() + "/events")).hasStatus(404);
        assertThat(get("/accounts/" + UUID.randomUUID() + "/versions/1")).hasStatus(404);
    }

    private MvcTestResult post(String uri, String body) {
        return http.post().uri(uri).header("Idempotency-Key", key())
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private MvcTestResult get(String uri) {
        return http.get().uri(uri).exchange();
    }
}
