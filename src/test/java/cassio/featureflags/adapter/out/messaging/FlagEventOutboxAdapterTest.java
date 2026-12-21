package cassio.featureflags.adapter.out.messaging;

import cassio.featureflags.application.TenantContext;
import cassio.featureflags.TestcontainersConfiguration;
import cassio.featureflags.domain.FeatureFlag;
import cassio.featureflags.domain.FlagAction;
import cassio.featureflags.domain.FlagType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;

@DataJpaTest
@Testcontainers(disabledWithoutDocker = true)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, FlagEventOutboxAdapter.class, FlagEventOutboxAdapterTest.Json.class})
class FlagEventOutboxAdapterTest {

    private static final UUID WORKSPACE = UUID.fromString("7a1c0e2e-4d5b-4c8e-9f10-2b3c4d5e6f70");

    private static final FeatureFlag FLAG = FeatureFlag.builder()
            .id(1L).workspaceId(WORKSPACE).flagName("checkout_v2").serviceName("billing")
            .type(FlagType.ROLLOUT).rollout(30)
            .environments(Map.of("prod", true)).tags(List.of("payments"))
            .owner("payments-team").expiresAt(LocalDate.of(2026, 9, 1))
            .enabled(true).build();

    @Autowired
    private FlagEventOutboxAdapter adapter;

    @Autowired
    private FlagEventOutboxRepository outbox;

    @Autowired
    private JsonMapper jsonMapper;

    @Test
    void shouldStoreTheEventInTheOutboxInsteadOfSendingIt() {
        MDC.put("correlator", "my-correlator");
        TenantContext.set("user-123", "ana@example.com", "Ana Lima", WORKSPACE);

        try {
            adapter.publish(FLAG, FlagAction.CREATED, "user-123");
        } finally {
            TenantContext.clear();
        }

        var stored = outbox.findAll();
        assertThat(stored).hasSize(1);
        assertThat(stored.getFirst().getMessageKey()).isEqualTo(WORKSPACE + ".billing.checkout_v2");
        var event = jsonMapper.readValue(stored.getFirst().getPayload(), FlagEvent.class);
        assertThat(event.eventId()).isNotNull();
        assertThat(event.occurredAt()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        assertThat(event.correlator()).isEqualTo("my-correlator");
        assertThat(event).usingRecursiveComparison().ignoringFields("eventId", "occurredAt", "correlator")
                .isEqualTo(FlagEvent.of(FLAG).action(FlagAction.CREATED).actorId("user-123").actorName("Ana Lima").build());
    }

    @Test
    void shouldTellWhichEnvironmentChanged() {
        adapter.publishEnvironmentChange(FLAG, "prod", true, "user-123");
        adapter.publishEnvironmentChange(FLAG, "dev", false, "user-123");

        var events = outbox.findAll().stream()
                .map(stored -> jsonMapper.readValue(stored.getPayload(), FlagEvent.class)).toList();
        assertThat(events).extracting(FlagEvent::action, FlagEvent::environment)
                .containsExactly(tuple(FlagAction.ENABLED, "prod"), tuple(FlagAction.DISABLED, "dev"));
        assertThat(events).extracting(FlagEvent::eventId).doesNotHaveDuplicates();
    }

    @AfterEach
    void clearCorrelator() {
        MDC.clear();
    }

    static class Json {

        @Bean
        JsonMapper jsonMapper() {
            return JsonMapper.builder().build();
        }
    }
}
