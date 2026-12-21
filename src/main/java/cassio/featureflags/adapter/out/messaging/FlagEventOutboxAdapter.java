package cassio.featureflags.adapter.out.messaging;

import cassio.featureflags.application.TenantContext;
import cassio.featureflags.adapter.in.web.filter.CorrelatorFilter;
import cassio.featureflags.application.port.out.FlagEventPublisher;
import cassio.featureflags.domain.FeatureFlag;
import cassio.featureflags.domain.FlagAction;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
public class FlagEventOutboxAdapter implements FlagEventPublisher {

    private final FlagEventOutboxRepository outbox;
    private final JsonMapper jsonMapper;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void publish(FeatureFlag flag, FlagAction action, String actorId) {
        store(FlagEvent.of(flag).action(action).actorId(actorId));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void publishEnvironmentChange(FeatureFlag flag, String env, boolean active, String actorId) {
        store(FlagEvent.of(flag)
                .action(active ? FlagAction.ENABLED : FlagAction.DISABLED)
                .environment(env)
                .actorId(actorId));
    }

    private void store(FlagEvent.FlagEventBuilder builder) {
        var event = builder
                .eventId(UUID.randomUUID())
                .occurredAt(Instant.now())
                .correlator(MDC.get(CorrelatorFilter.MDC_KEY))
                .actorName(TenantContext.getUserName())
                .build();
        var key = event.workspaceId() + "." + event.serviceName() + "." + event.flagName();
        outbox.save(new FlagEventOutboxEntity(key, jsonMapper.writeValueAsString(event)));
        log.debug("Event stored in outbox [eventId={}, key={}, action={}, env={}, actorId={}]",
                event.eventId(), key, event.action(), event.environment(), event.actorId());
    }
}
