package cassio.featureflags.adapter.out.messaging;

import cassio.featureflags.domain.FeatureFlag;
import cassio.featureflags.domain.FlagAction;
import cassio.featureflags.domain.FlagType;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Builder;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Builder
public record FlagEvent(
        UUID eventId,
        Instant occurredAt,
        String correlator,
        UUID workspaceId,
        String flagName,
        String serviceName,
        FlagType type,
        Integer rollout,
        Map<String, Boolean> environments,
        @JsonInclude(JsonInclude.Include.NON_NULL) String environment,
        List<String> tags,
        String owner,
        LocalDate expiresAt,
        boolean enabled,
        FlagAction action,
        String actorId,
        String actorName
) {
    static FlagEventBuilder of(FeatureFlag flag) {
        return builder()
                .workspaceId(flag.getWorkspaceId())
                .flagName(flag.getFlagName())
                .serviceName(flag.getServiceName())
                .type(flag.getType())
                .rollout(flag.getRollout())
                .environments(flag.getEnvironments())
                .tags(flag.getTags())
                .owner(flag.getOwner())
                .expiresAt(flag.getExpiresAt())
                .enabled(flag.isEnabled());
    }
}
