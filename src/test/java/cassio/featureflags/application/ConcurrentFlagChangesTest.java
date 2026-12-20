package cassio.featureflags.application;

import cassio.featureflags.TestcontainersConfiguration;
import cassio.featureflags.application.port.in.FeatureFlagUseCase;
import cassio.featureflags.application.port.in.FeatureFlagUseCase.CreateFlagCommand;
import cassio.featureflags.application.port.in.FeatureFlagUseCase.ListFlagsQuery;
import cassio.featureflags.application.port.in.FeatureFlagUseCase.PatchFlagCommand;
import cassio.featureflags.application.port.out.FlagStateStore;
import cassio.featureflags.domain.FlagType;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
class ConcurrentFlagChangesTest {

    private final UUID workspace = UUID.randomUUID();

    @Autowired FeatureFlagUseCase useCase;
    @MockitoBean FlagStateStore flagStateStore;
    @MockitoBean JwtDecoder jwtDecoder;

    @RepeatedTest(10)
    void shouldKeepEveryChangeMadeAtTheSameTime() throws Exception {
        inWorkspace(() -> useCase.create(new CreateFlagCommand(
                "new-checkout", "checkout", FlagType.BOOLEAN, null, Map.of(), List.of(), null, null)));

        atTheSameTime(List.of(
                () -> useCase.setEnvironmentState("new-checkout", "dev", true),
                () -> useCase.setEnvironmentState("new-checkout", "staging", true),
                () -> useCase.setEnvironmentState("new-checkout", "prod", true),
                () -> useCase.patch("new-checkout", new PatchFlagCommand(null, null, null, null, "ana", null, null))));

        var flag = inWorkspace(() -> useCase.listFlags(new ListFlagsQuery(null, null, null, null))).getFirst();
        assertThat(flag.getEnvironments()).isEqualTo(Map.of("dev", true, "staging", true, "prod", true));
        assertThat(flag.getOwner()).isEqualTo("ana");
    }

    private void atTheSameTime(List<Callable<?>> changes) throws Exception {
        var start = new CyclicBarrier(changes.size());
        try (var executor = Executors.newFixedThreadPool(changes.size())) {
            var results = changes.stream().map(change -> executor.submit(() -> {
                start.await();
                return inWorkspace(change);
            })).toList();
            for (var result : results) result.get();
        }
    }

    private <T> T inWorkspace(Callable<T> action) throws Exception {
        TenantContext.set("ana", "ana@example.com", "Ana", workspace);
        try {
            return action.call();
        } finally {
            TenantContext.clear();
        }
    }
}
