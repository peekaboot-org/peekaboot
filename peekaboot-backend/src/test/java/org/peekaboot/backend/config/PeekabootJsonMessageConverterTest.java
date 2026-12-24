package org.peekaboot.backend.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.domain.scheduledtasks.ScheduledTaskInfo;
import org.peekaboot.backend.domain.scheduledtasks.TaskExecutionStatus;
import org.peekaboot.backend.domain.scheduledtasks.TaskType;
import org.peekaboot.backend.sqlstudio.RunResult;
import org.peekaboot.backend.sqlstudio.web.RunRequest;
import org.peekaboot.backend.sqlstudio.web.Unlogged;
import org.springframework.core.ResolvableType;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.http.MockHttpOutputMessage;

class PeekabootJsonMessageConverterTest {

    private final PeekabootJsonMessageConverter converter = new PeekabootJsonMessageConverter();

    @Test
    void writesOnlyPeekabootsOwnTypes() {
        assertThat(converter.canWrite(ScheduledTaskInfo.class, MediaType.APPLICATION_JSON))
                .isTrue();
        assertThat(converter.canWrite(
                        ResolvableType.forClass(ScheduledTaskInfo.class),
                        ScheduledTaskInfo.class,
                        MediaType.APPLICATION_JSON))
                .isTrue();

        // the host's own response types keep the host's converters
        assertThat(converter.canWrite(ProblemDetail.class, MediaType.APPLICATION_JSON))
                .isFalse();
        assertThat(converter.canWrite(Map.class, MediaType.APPLICATION_JSON)).isFalse();
    }

    @Test
    void readsNoBodyButThoseOfSqlStudio() {
        assertThat(converter.canRead(ResolvableType.forClass(RunRequest.class), MediaType.APPLICATION_JSON))
                .isTrue();
        assertThat(converter.canRead(ResolvableType.forClass(RunRequest.class), MediaType.TEXT_PLAIN))
                .isFalse();
        assertThat(converter.canRead(ResolvableType.forClass(Map.class), MediaType.APPLICATION_JSON))
                .isFalse();
        // of the engine, one package up
        assertThat(converter.canRead(ResolvableType.forClass(RunResult.class), MediaType.APPLICATION_JSON))
                .isFalse();
    }

    @Test
    void readsARunRequest() throws Exception {
        assertThat(read("{\"id\":\"1\",\"dataSource\":\"orders\",\"sql\":\"select 1\",\"commit\":true}"))
                .isEqualTo(new RunRequest("1", "orders", new Unlogged<>("select 1"), true));
    }

    /** A commit is never assumed either way. */
    @Test
    void refusesARunRequestThatDoesNotSayWhetherToCommit() {
        assertThatThrownBy(() -> read("{\"id\":\"1\",\"dataSource\":\"orders\",\"sql\":\"select 1\"}"))
                .isInstanceOf(HttpMessageNotReadableException.class);
    }

    /** Jackson's own message would quote the statement, and Spring logs it. */
    @ParameterizedTest
    @ValueSource(strings = {"{\"sql\": hush }", "{\"commit\": \"hush\"}", "hush", ""})
    void anUnreadableBodyIsNotQuoted(String body) {
        assertThatThrownBy(() -> read(body))
                .isInstanceOf(HttpMessageNotReadableException.class)
                .hasNoCause()
                .message()
                .doesNotContain("hush");
    }

    private Object read(String body) throws IOException {
        return converter.read(
                ResolvableType.forClass(RunRequest.class),
                new MockHttpInputMessage(body.getBytes(StandardCharsets.UTF_8)),
                null);
    }

    @Test
    void readsNoneOfPeekabootsOtherTypes() {
        assertThat(converter.canRead(ScheduledTaskInfo.class, MediaType.APPLICATION_JSON))
                .isFalse();
        assertThat(converter.canRead(ResolvableType.forClass(ScheduledTaskInfo.class), MediaType.APPLICATION_JSON))
                .isFalse();
    }

    /** The wire shape the dashboard reads: camelCase, nulls present, Instants as ISO-8601 strings. */
    @Test
    void writesCamelCaseNullsAndIsoInstants() throws Exception {
        ScheduledTaskInfo task = new ScheduledTaskInfo(
                "org.example.Job.run",
                TaskType.CRON,
                "0 0 * * * *",
                "every hour",
                null,
                Instant.parse("2026-09-01T10:00:00.123456Z"),
                TaskExecutionStatus.SUCCESS,
                null,
                Instant.parse("2026-09-01T11:00:00Z"));
        MockHttpOutputMessage message = new MockHttpOutputMessage();

        converter.write(task, MediaType.APPLICATION_JSON, message);

        assertThat(message.getBodyAsString())
                .isEqualTo("{\"target\":\"org.example.Job.run\",\"type\":\"CRON\",\"schedule\":\"0 0 * * * *\","
                        + "\"scheduleDescription\":\"every hour\",\"intervalMs\":null,"
                        + "\"lastExecution\":\"2026-09-01T10:00:00.123456Z\",\"lastStatus\":\"SUCCESS\","
                        + "\"lastException\":null,\"nextExecution\":\"2026-09-01T11:00:00Z\"}");
    }
}
