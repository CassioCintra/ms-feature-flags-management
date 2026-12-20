package cassio.featureflags.application;

import cassio.featureflags.application.TenantContext;
import cassio.featureflags.application.port.in.FeatureFlagUseCase;
import cassio.featureflags.application.port.out.FeatureFlagRepository;
import cassio.featureflags.application.port.out.FlagEventPublisher;
import cassio.featureflags.domain.EvaluationContext;
import cassio.featureflags.domain.EvaluationResult;
import cassio.featureflags.domain.FeatureFlag;
import cassio.featureflags.domain.FlagAction;
import cassio.featureflags.domain.exception.ExpirationInThePastException;
import cassio.featureflags.domain.exception.FeatureFlagAlreadyExistsException;
import cassio.featureflags.domain.exception.FeatureFlagNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Slf4j
@Service
public class FeatureFlagService implements FeatureFlagUseCase {

    private static final ZoneOffset LAST_TIME_ZONE_TO_CHANGE_DAY = ZoneOffset.ofHours(-12);

    private final FeatureFlagRepository repository;
    private final FlagEventPublisher eventPublisher;
    private final ApplicationEventPublisher applicationEvents;
    private final List<String> environments;

    public FeatureFlagService(FeatureFlagRepository repository, FlagEventPublisher eventPublisher,
                              ApplicationEventPublisher applicationEvents,
                              @Value("${feature-flag.environments}") List<String> environments) {
        this.repository = repository;
        this.eventPublisher = eventPublisher;
        this.applicationEvents = applicationEvents;
        this.environments = environments;
    }

    @Override
    @Transactional
    public FeatureFlag create(CreateFlagCommand command) {
        requireExpirationNotPassed(command.flagName(), command.expiresAt());
        log.debug("Checking existence [flagName={}]", command.flagName());

        if (repository.existsByFlagName(TenantContext.getWorkspaceId(), command.flagName())) {
            log.warn("Flag already exists [flagName={}]", command.flagName());
            throw FeatureFlagAlreadyExistsException.alreadyExists(command.flagName());
        }

        var flag = FeatureFlag.builder()
                .workspaceId(TenantContext.getWorkspaceId())
                .flagName(command.flagName())
                .serviceName(command.serviceName())
                .type(command.type())
                .rollout(command.rollout())
                .environments(disableAll(command.environments()))
                .tags(command.tags())
                .owner(command.owner())
                .expiresAt(command.expiresAt())
                .enabled(false)
                .build();

        var persistedFlag = repository.save(flag);
        log.debug("Flag persisted [id={}, flagName={}]", persistedFlag.getId(), persistedFlag.getFlagName());

        applicationEvents.publishEvent(new FlagStateChanged(persistedFlag, false));
        eventPublisher.publish(persistedFlag, FlagAction.CREATED, TenantContext.getUserId());
        return persistedFlag;
    }

    @Override
    @Transactional
    public FeatureFlag patch(String key, PatchFlagCommand command) {
        log.debug("Looking up flag for patch [key={}]", key);

        var flag = repository.findByFlagNameForUpdate(TenantContext.getWorkspaceId(), key)
                .orElseThrow(() -> {
                    log.warn("Flag not found for patch [key={}]", key);
                    return FeatureFlagNotFoundException.notFound(key);
                });

        if (!Objects.equals(command.expiresAt(), flag.getExpiresAt())) {
            requireExpirationNotPassed(key, command.expiresAt());
        }

        var builder = patchFlagFields(command, flag);

        var updatedFlag = repository.save(builder.build());
        log.debug("Flag patched [key={}]", key);

        applicationEvents.publishEvent(new FlagStateChanged(updatedFlag, false));
        publishChanges(flag, updatedFlag);
        return updatedFlag;
    }

    @Override
    @Transactional
    public FeatureFlag setEnvironmentState(String key, String env, boolean enabled) {
        log.debug("Looking up flag for environment change [key={}, env={}, enabled={}]", key, env, enabled);

        var flag = repository.findByFlagNameForUpdate(TenantContext.getWorkspaceId(), key)
                .orElseThrow(() -> {
                    log.warn("Flag not found for environment change [key={}, env={}]", key, env);
                    return FeatureFlagNotFoundException.notFound(key);
                });

        if (!environments.contains(env) && !flag.hasEnvironment(env)) {
            log.warn("Environment not found [key={}, env={}]", key, env);
            throw FeatureFlagNotFoundException.environmentNotFound(env);
        }

        if (flag.resolveActiveState(env) == enabled) {
            log.debug("Environment already in the requested state [key={}, env={}, enabled={}]", key, env, enabled);
            return flag;
        }

        var updatedFlag = repository.save(flag.withEnvironmentState(env, enabled, environments));
        log.debug("Flag environment changed [key={}, env={}, enabled={}]", key, env, enabled);

        applicationEvents.publishEvent(new FlagStateChanged(updatedFlag, false));
        publishChanges(flag, updatedFlag);
        return updatedFlag;
    }

    private void publishChanges(FeatureFlag previous, FeatureFlag updated) {
        var actorId = TenantContext.getUserId();
        var environmentChanges = updated.environmentChangesSince(previous, environments);
        environmentChanges.forEach((env, active) ->
                eventPublisher.publishEnvironmentChange(updated, env, active, actorId));

        boolean onlyInactiveSwitchesChanged = environmentChanges.isEmpty() && !updated.hasSameSwitchesAs(previous);
        if (onlyInactiveSwitchesChanged || !updated.hasSameDetailsAs(previous)) {
            eventPublisher.publish(updated, FlagAction.UPDATED, actorId);
        }
    }

    private static void requireExpirationNotPassed(String key, LocalDate expiresAt) {
        if (expiresAt == null || !expiresAt.isBefore(LocalDate.now(LAST_TIME_ZONE_TO_CHANGE_DAY))) return;
        log.warn("Expiration date already passed [key={}, expiresAt={}]", key, expiresAt);
        throw new ExpirationInThePastException();
    }

    private static Map<String, Boolean> disableAll(Map<String, Boolean> environments) {
        if (environments == null || environments.isEmpty()) return Map.of();
        return environments.keySet().stream().collect(Collectors.toMap(k -> k, k -> false));
    }

    private static FeatureFlag.FeatureFlagBuilder patchFlagFields(PatchFlagCommand command, FeatureFlag flag) {
        FeatureFlag.FeatureFlagBuilder builder = flag.toBuilder();
        if (command.type() != null)         builder.type(command.type());
        if (command.rollout() != null)      builder.rollout(command.rollout());
        if (command.environments() != null) builder.environments(command.environments());
        if (command.tags() != null)         builder.tags(command.tags());
        if (command.owner() != null)     builder.owner(command.owner());
        if (command.expiresAt() != null) builder.expiresAt(command.expiresAt());
        if (command.enabled() != null)   builder.enabled(command.enabled());
        return builder;
    }

    @Override
    @Transactional
    public void delete(String key) {
        log.debug("Looking up flag for deletion [key={}]", key);

        var flag = repository.findByFlagName(TenantContext.getWorkspaceId(), key)
                .orElseThrow(() -> {
                    log.warn("Flag not found for deletion [key={}]", key);
                    return FeatureFlagNotFoundException.notFound(key);
                });

        repository.delete(flag);
        log.debug("Flag deleted [key={}]", key);

        applicationEvents.publishEvent(new FlagStateChanged(flag, true));
        eventPublisher.publish(flag, FlagAction.DELETED, TenantContext.getUserId());
    }

    @Override
    @Transactional(readOnly = true)
    public List<FeatureFlag> listFlags(ListFlagsQuery query) {
        log.debug("Listing flags [service={}, env={}, type={}, search={}]",
                query.service(), query.env(), query.type(), query.search());
        return repository.findAll(TenantContext.getWorkspaceId(), query.service(), query.env(), query.type(), query.search());
    }

    @Override
    @Transactional(readOnly = true)
    public EvaluationResult evaluate(String key, EvaluationContext context) {
        log.debug("Evaluating flag [key={}, userId={}, env={}]",
                key, context.userId(), context.env());

        var flag = repository.findByFlagName(TenantContext.getWorkspaceId(), key)
                .orElseThrow(() -> FeatureFlagNotFoundException.notFound(key));

        return flag.evaluate(context);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, EvaluationResult> evaluateBatch(List<String> keys, EvaluationContext context) {
        log.debug("Evaluating batch [count={}, userId={}, env={}]",
                keys.size(), context.userId(), context.env());

        return repository.findByFlagNameIn(TenantContext.getWorkspaceId(), keys).stream()
                .collect(Collectors.toMap(
                        FeatureFlag::getFlagName,
                        flag -> flag.evaluate(context)));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ServiceInfo> getServices() {
        var workspaceId = TenantContext.getWorkspaceId();
        return repository.findDistinctServiceNames(workspaceId).stream()
                .map(svc -> new ServiceInfo(svc, repository.findAll(workspaceId, svc, null, null, null)))
                .toList();
    }
}
