package cassio.featureflags.domain;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class FeatureFlagTest {

    private static final List<String> KNOWN_ENVIRONMENTS = List.of("dev", "staging", "prod");

    private static FeatureFlag flag(boolean enabled, Map<String, Boolean> environments) {
        return FeatureFlag.builder().flagName("new-checkout").enabled(enabled).environments(environments).build();
    }

    @Test
    void shouldChangeOnlyTheRequestedEnvironment() {
        var flag = flag(true, Map.of("dev", false, "staging", true, "prod", false));

        var changed = flag.withEnvironmentState("dev", true, KNOWN_ENVIRONMENTS);

        assertThat(changed.isEnabled()).isTrue();
        assertThat(changed.getEnvironments()).isEqualTo(Map.of("dev", true, "staging", true, "prod", false));
    }

    @Test
    void shouldTurnTheFlagOnWithoutWakingOtherEnvironmentsWhenItWasOff() {
        var flag = flag(false, Map.of("dev", false, "staging", true));

        var changed = flag.withEnvironmentState("dev", true, KNOWN_ENVIRONMENTS);

        assertThat(changed.isEnabled()).isTrue();
        assertThat(changed.getEnvironments()).isEqualTo(Map.of("dev", true, "staging", false, "prod", false));
    }

    @Test
    void shouldKeepTheOtherEnvironmentsOnWhenTheFlagHadNoEnvironments() {
        var changed = flag(true, Map.of()).withEnvironmentState("prod", false, KNOWN_ENVIRONMENTS);

        assertThat(changed.isEnabled()).isTrue();
        assertThat(changed.getEnvironments()).isEqualTo(Map.of("dev", true, "staging", true, "prod", false));
    }

    @Test
    void shouldKeepEnvironmentsThatOnlyTheFlagHas() {
        var changed = flag(true, Map.of("qa", true)).withEnvironmentState("dev", true, KNOWN_ENVIRONMENTS);

        assertThat(changed.getEnvironments()).isEqualTo(Map.of("qa", true, "dev", true, "staging", false, "prod", false));
    }
}
