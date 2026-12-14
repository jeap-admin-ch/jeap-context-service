package ch.admin.bit.jeap.context.web.api.repositories;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.testsupport.Fixtures;
import ch.admin.bit.jeap.context.testsupport.IndexingIntegrationTestBase;
import com.jayway.jsonpath.JsonPath;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItems;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RepositoriesApiIT extends IndexingIntegrationTestBase {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private MeterRegistry meterRegistry;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private IndexingProperties properties;

    @Test
    void repositories_withReadRole_listsTheConfiguredRepositories() throws Exception {
        mockMvc.perform(get(RepositoriesController.PATH)
                        .header(HttpHeaders.AUTHORIZATION, bearer(REPOSITORIES_READ)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id").value(hasItems(Fixtures.APP, Fixtures.DOCS, Fixtures.LIFECYCLE)))
                .andExpect(jsonPath("$[0].uri").value(Fixtures.APP_REPOSITORY.uri()))
                .andExpect(jsonPath("$[0].branch").value("main"));
    }

    @Test
    void repositories_withoutToken_isUnauthorized() throws Exception {
        mockMvc.perform(get(RepositoriesController.PATH)).andExpect(status().isUnauthorized());
        mockMvc.perform(post(RepositoriesController.PATH + "/indexing")).andExpect(status().isUnauthorized());
    }

    @Test
    void repositories_withAnotherRole_isForbidden() throws Exception {
        mockMvc.perform(get(RepositoriesController.PATH).header(HttpHeaders.AUTHORIZATION, bearer(CONTENT_READ)))
                .andExpect(status().isForbidden());
    }

    @Test
    void indexing_needsTheIndexRole() throws Exception {
        mockMvc.perform(post(RepositoriesController.PATH + "/" + Fixtures.DOCS + "/indexing")
                        .header(HttpHeaders.AUTHORIZATION, bearer(REPOSITORIES_READ)))
                .andExpect(status().isForbidden());
    }

    @Test
    void indexing_unknownRepository_isNotFound() throws Exception {
        mockMvc.perform(post(RepositoriesController.PATH + "/not-configured/indexing")
                        .header(HttpHeaders.AUTHORIZATION, bearer(REPOSITORIES_INDEX)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.submission").value("UNKNOWN_REPOSITORY"));
    }

    @Test
    void indexing_isAccepted_andReportedThroughTheStatus() throws Exception {
        String lastRunBefore = lastRunAt(repositoryJson(Fixtures.DOCS));
        mockMvc.perform(post(RepositoriesController.PATH + "/" + Fixtures.DOCS + "/indexing?force=true")
                        .header(HttpHeaders.AUTHORIZATION, bearer(REPOSITORIES_INDEX)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.submission").value("ACCEPTED"));

        Instant deadline = Instant.now().plus(Duration.ofSeconds(60));
        String body;
        do {
            Thread.sleep(200);
            body = repositoryJson(Fixtures.DOCS);
        } while (!finishedSince(body, lastRunBefore) && Instant.now().isBefore(deadline));

        assertThat(JsonPath.<String>read(body, "$.status.lastRunOutcome")).isEqualTo("INDEXED");
        assertThat(JsonPath.<Integer>read(body, "$.status.active.files")).isEqualTo(1);
        assertThat(JsonPath.<Integer>read(body, "$.status.active.languages.markdown")).isEqualTo(1);
        assertThat(JsonPath.<String>read(body, "$.status.active.commitSha")).hasSize(40);
    }

    @Test
    void indexingAll_isMeasuredAsOneRun_untilTheLastRepositoryIsDone() throws Exception {
        long before = allRunsCount();
        mockMvc.perform(post(RepositoriesController.PATH + "/indexing")
                        .header(HttpHeaders.AUTHORIZATION, bearer(REPOSITORIES_INDEX)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$[*].repositoryId").value(hasItems(Fixtures.APP, Fixtures.DOCS, Fixtures.CODE)));

        Instant deadline = Instant.now().plus(Duration.ofSeconds(60));
        while (allRunsCount() == before && Instant.now().isBefore(deadline)) {
            Thread.sleep(200);
        }

        assertThat(allRunsCount()).isEqualTo(before + 1);
        for (String repositoryId : List.of(Fixtures.APP, Fixtures.DOCS, Fixtures.LIFECYCLE, Fixtures.CODE)) {
            assertThat(JsonPath.<Boolean>read(repositoryJson(repositoryId), "$.status.running"))
                    .as("%s is still running when the run over all has ended", repositoryId).isFalse();
        }
    }

    @Test
    void indexing_ofARepositoryStillQueued_isAccepted_withoutQueueingItAgain() throws Exception {
        long before = allRunsCount();
        String all = mockMvc.perform(post(RepositoriesController.PATH + "/indexing")
                        .header(HttpHeaders.AUTHORIZATION, bearer(REPOSITORIES_INDEX)))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        List<String> ids = JsonPath.read(all, "$[*].repositoryId");
        String last = ids.getLast();

        var answer = mockMvc.perform(post(RepositoriesController.PATH + "/" + last + "/indexing")
                        .header(HttpHeaders.AUTHORIZATION, bearer(REPOSITORIES_INDEX)))
                .andReturn().getResponse();

        // the last of the run over all usually still waits; it may have started or ended meanwhile
        String submission = JsonPath.read(answer.getContentAsString(), "$.submission");
        assertThat(submission).isIn("ALREADY_QUEUED", "ALREADY_RUNNING", "ACCEPTED");
        assertThat(answer.getStatus()).isEqualTo(submission.equals("ALREADY_RUNNING") ? 409 : 202);

        Instant deadline = Instant.now().plus(Duration.ofSeconds(60));
        while ((allRunsCount() == before || JsonPath.<Boolean>read(repositoryJson(last), "$.status.running"))
                && Instant.now().isBefore(deadline)) {
            Thread.sleep(200);
        }
        assertThat(allRunsCount()).isEqualTo(before + 1);
    }

    @Test
    void anExpiredLease_isNotReportedAsRunning() throws Exception {
        String owner = "expired-status-test";
        jdbc.update("INSERT INTO repository_state (repository_id) VALUES (?) ON CONFLICT DO NOTHING", Fixtures.TESTS);
        jdbc.update("""
                UPDATE repository_state
                SET run_state = 'RUNNING', run_owner = ?,
                    run_started_at = now() - (? * interval '1 millisecond')
                WHERE repository_id = ?
                """, owner, properties.indexing().leaseTimeout().toMillis() + 1, Fixtures.TESTS);
        try {
            mockMvc.perform(get(RepositoriesController.PATH + "/" + Fixtures.TESTS)
                            .header(HttpHeaders.AUTHORIZATION, bearer(REPOSITORIES_READ)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status.running").value(false));
        } finally {
            jdbc.update("""
                    UPDATE repository_state SET run_state = 'IDLE', run_owner = NULL
                    WHERE repository_id = ? AND run_owner = ?
                    """, Fixtures.TESTS, owner);
        }
    }

    private long allRunsCount() {
        Timer timer = meterRegistry.find("jeap.context.runs.all").tag("trigger", "api").timer();
        return timer == null ? 0 : timer.count();
    }

    private String repositoryJson(String repositoryId) throws Exception {
        return mockMvc.perform(get(RepositoriesController.PATH + "/" + repositoryId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(REPOSITORIES_READ)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private static String lastRunAt(String body) {
        Object status = JsonPath.read(body, "$.status");
        return status == null ? null : JsonPath.read(body, "$.status.lastRunAt");
    }

    private static boolean finishedSince(String body, String lastRunBefore) {
        String lastRun = lastRunAt(body);
        return lastRun != null && !lastRun.equals(lastRunBefore)
                && !Boolean.TRUE.equals(JsonPath.read(body, "$.status.running"));
    }
}
