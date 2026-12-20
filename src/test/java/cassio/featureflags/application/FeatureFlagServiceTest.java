package cassio.featureflags.application;

import cassio.featureflags.application.TenantContext;
import cassio.featureflags.application.port.in.FeatureFlagUseCase.CreateFlagCommand;
import cassio.featureflags.application.port.in.FeatureFlagUseCase.ListFlagsQuery;
import cassio.featureflags.application.port.in.FeatureFlagUseCase.PatchFlagCommand;
import cassio.featureflags.application.port.in.FeatureFlagUseCase.ServiceInfo;
import cassio.featureflags.application.port.out.FeatureFlagRepository;
import cassio.featureflags.application.port.out.FlagEventPublisher;
import cassio.featureflags.domain.EvaluationContext;
import cassio.featureflags.domain.EvaluationResult;
import cassio.featureflags.domain.FeatureFlag;
import cassio.featureflags.domain.FlagAction;
import cassio.featureflags.domain.FlagType;
import cassio.featureflags.domain.exception.ExpirationInThePastException;
import cassio.featureflags.domain.exception.FeatureFlagAlreadyExistsException;
import cassio.featureflags.domain.exception.FeatureFlagNotFoundException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FeatureFlagServiceTest {

    @Mock
    private FeatureFlagRepository repository;

    @Mock
    private FlagEventPublisher eventPublisher;

    @Mock
    private ApplicationEventPublisher applicationEvents;

    private FeatureFlagService service;

    private static final String ACTOR_ID = "user-123";
    private static final UUID WORKSPACE = UUID.fromString("7a1c0e2e-4d5b-4c8e-9f10-2b3c4d5e6f70");

    @BeforeEach
    void setUp() {
        service = new FeatureFlagService(repository, eventPublisher, applicationEvents, List.of("dev", "staging", "prod"));
        TenantContext.set(ACTOR_ID, "user@test.com", "Test User", WORKSPACE);
    }

    @AfterEach
    void clearTenantContext() {
        TenantContext.clear();
    }

    private FeatureFlag booleanFlag(Long id, String name, String svc, boolean enabled) {
        return FeatureFlag.builder()
                .id(id)
                .flagName(name)
                .serviceName(svc)
                .type(FlagType.BOOLEAN)
                .environments(Map.of("prod", true))
                .tags(List.of())
                .enabled(enabled)
                .build();
    }

    @Test
    void shouldCreateFlagWithAllEnvironmentsDisabledRegardlessOfInput() {
        CreateFlagCommand cmd = new CreateFlagCommand(
                "checkout_v2", "billing", FlagType.ROLLOUT, 30,
                Map.of("production", true, "staging", true), List.of("payments"), "payments-team",
                LocalDate.of(2099, 9, 1));

        FeatureFlag saved = FeatureFlag.builder()
                .id(1L).flagName("checkout_v2").serviceName("billing")
                .type(FlagType.ROLLOUT).rollout(30)
                .environments(Map.of("production", false, "staging", false)).tags(List.of("payments"))
                .owner("payments-team").expiresAt(LocalDate.of(2099, 9, 1))
                .enabled(false).build();

        when(repository.existsByFlagName(WORKSPACE, "checkout_v2")).thenReturn(false);
        when(repository.save(any())).thenReturn(saved);

        FeatureFlag result = service.create(cmd);

        assertThat(result.isEnabled()).isFalse();
        assertThat(result.getEnvironments()).containsEntry("production", false).containsEntry("staging", false);

        ArgumentCaptor<FeatureFlag> captor = ArgumentCaptor.forClass(FeatureFlag.class);
        verify(repository).save(captor.capture());
        // garante que o service forçou false em todos os ambientes, ignorando o que veio no comando
        assertThat(captor.getValue().getEnvironments())
                .containsEntry("production", false)
                .containsEntry("staging", false);
        verify(applicationEvents).publishEvent(new FlagStateChanged(saved, false));
        verify(eventPublisher).publish(saved, FlagAction.CREATED, ACTOR_ID);
    }

    @Test
    void shouldCreateFlagInTheWorkspaceOfTheRequest() {
        when(repository.existsByFlagName(WORKSPACE, "my-flag")).thenReturn(false);
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        service.create(new CreateFlagCommand("my-flag", "billing", FlagType.BOOLEAN, null, Map.of(), List.of(), null, null));

        var captor = ArgumentCaptor.forClass(FeatureFlag.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().getWorkspaceId()).isEqualTo(WORKSPACE);
    }

    @Test
    void shouldRefuseToWorkWithoutAWorkspaceInTheRequest() {
        TenantContext.set(ACTOR_ID, "user@test.com", "Test User", null);

        assertThatThrownBy(() -> service.listFlags(new ListFlagsQuery(null, null, null, null)))
                .isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(repository);
    }

    @Test
    void shouldThrowWhenCreatingFlagWithDuplicateKey() {
        when(repository.existsByFlagName(WORKSPACE, "dup")).thenReturn(true);

        assertThatThrownBy(() -> service.create(new CreateFlagCommand(
                "dup", "billing", FlagType.BOOLEAN, null, Map.of(), List.of(), null, null)))
                .isInstanceOf(FeatureFlagAlreadyExistsException.class);

        verify(repository, never()).save(any());
    }

    // ── PATCH ─────────────────────────────────────────────────────────────────

    @Test
    void shouldPatchMetadataAndPublishUpdatedEvent() {
        FeatureFlag existing = booleanFlag(1L, "my-flag", "billing", false);
        FeatureFlag updated = existing.toBuilder().rollout(50).type(FlagType.ROLLOUT).build();
        PatchFlagCommand cmd = new PatchFlagCommand(FlagType.ROLLOUT, 50, null, null, null, null, null);

        when(repository.findByFlagNameForUpdate(WORKSPACE, "my-flag")).thenReturn(Optional.of(existing));
        when(repository.save(any())).thenReturn(updated);

        service.patch("my-flag", cmd);

        verify(applicationEvents).publishEvent(new FlagStateChanged(updated, false));
        verify(eventPublisher).publish(updated, FlagAction.UPDATED, ACTOR_ID);
    }

    private FeatureFlag patch(FeatureFlag existing, PatchFlagCommand command) {
        when(repository.findByFlagNameForUpdate(WORKSPACE, "my-flag")).thenReturn(Optional.of(existing));
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        return service.patch("my-flag", command);
    }

    private static LocalDate yesterdayEverywhere() {
        return LocalDate.now(ZoneOffset.ofHours(-12)).minusDays(1);
    }

    @Test
    void shouldRefuseToCreateAFlagThatHasAlreadyExpired() {
        var command = new CreateFlagCommand("old", "billing", FlagType.BOOLEAN, null,
                Map.of(), List.of(), null, yesterdayEverywhere());

        assertThatThrownBy(() -> service.create(command)).isInstanceOf(ExpirationInThePastException.class);

        verifyNoInteractions(repository, eventPublisher);
    }

    @Test
    void shouldRefuseToMoveTheExpirationToThePast() {
        when(repository.findByFlagNameForUpdate(WORKSPACE, "my-flag"))
                .thenReturn(Optional.of(booleanFlag(1L, "my-flag", "billing", true)));
        var command = new PatchFlagCommand(null, null, null, null, null, yesterdayEverywhere(), null);

        assertThatThrownBy(() -> service.patch("my-flag", command)).isInstanceOf(ExpirationInThePastException.class);

        verify(repository, never()).save(any());
    }

    @Test
    void shouldAcceptTheExpirationOfTodayInTheTimeZoneOfThePerson() {
        var today = LocalDate.now(ZoneOffset.ofHours(-12));

        var patched = patch(booleanFlag(1L, "my-flag", "billing", true),
                new PatchFlagCommand(null, null, null, null, null, today, null));

        assertThat(patched.getExpiresAt()).isEqualTo(today);
    }

    @Test
    void shouldKeepEditingAFlagThatHasExpired() {
        var expired = booleanFlag(1L, "my-flag", "billing", true).toBuilder().expiresAt(yesterdayEverywhere()).build();

        var patched = patch(expired, new PatchFlagCommand(null, null, null, null, "ana", expired.getExpiresAt(), null));

        assertThat(patched.getOwner()).isEqualTo("ana");
    }

    @Test
    void shouldPublishOneEventForEachEnvironmentThatChanged() {
        var existing = booleanFlag(1L, "my-flag", "billing", true);

        var patched = patch(existing, new PatchFlagCommand(null, null,
                Map.of("dev", true, "staging", false, "prod", false), null, null, null, null));

        verify(eventPublisher).publishEnvironmentChange(patched, "dev", true, ACTOR_ID);
        verify(eventPublisher).publishEnvironmentChange(patched, "prod", false, ACTOR_ID);
        verifyNoMoreInteractions(eventPublisher);
    }

    @Test
    void shouldPublishOnlyTheEnvironmentsThatTheGeneralSwitchAffects() {
        var patched = patch(booleanFlag(1L, "my-flag", "billing", false),
                new PatchFlagCommand(null, null, null, null, null, null, true));

        verify(applicationEvents).publishEvent(new FlagStateChanged(patched, false));
        verify(eventPublisher).publishEnvironmentChange(patched, "prod", true, ACTOR_ID);
        verifyNoMoreInteractions(eventPublisher);
    }

    @Test
    void shouldPublishBothKindsOfEventWhenDetailsAndEnvironmentsChange() {
        var patched = patch(booleanFlag(1L, "my-flag", "billing", true),
                new PatchFlagCommand(null, null, null, null, "ana", null, false));

        verify(eventPublisher).publishEnvironmentChange(patched, "prod", false, ACTOR_ID);
        verify(eventPublisher).publish(patched, FlagAction.UPDATED, ACTOR_ID);
        verifyNoMoreInteractions(eventPublisher);
    }

    @Test
    void shouldPublishUpdatedWhenOnlyInactiveSwitchesChange() {
        var patched = patch(booleanFlag(1L, "my-flag", "billing", false),
                new PatchFlagCommand(null, null, Map.of("dev", true), null, null, null, null));

        verify(eventPublisher).publish(patched, FlagAction.UPDATED, ACTOR_ID);
        verifyNoMoreInteractions(eventPublisher);
    }

    @Test
    void shouldPublishNothingWhenThePatchChangesNothing() {
        patch(booleanFlag(1L, "my-flag", "billing", true),
                new PatchFlagCommand(FlagType.BOOLEAN, null, Map.of("prod", true), List.of(), null, null, true));

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void shouldThrowWhenPatchingNonExistentFlag() {
        when(repository.findByFlagNameForUpdate(WORKSPACE, "ghost")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.patch("ghost",
                new PatchFlagCommand(null, null, null, null, null, null, null)))
                .isInstanceOf(FeatureFlagNotFoundException.class);
    }

    // ── ENVIRONMENT ───────────────────────────────────────────────────────────

    @Test
    void shouldChangeTheEnvironmentAndPublishEnabledEvent() {
        when(repository.findByFlagNameForUpdate(WORKSPACE, "my-flag"))
                .thenReturn(Optional.of(booleanFlag(1L, "my-flag", "billing", true)));
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        var changed = service.setEnvironmentState("my-flag", "dev", true);

        assertThat(changed.getEnvironments()).isEqualTo(Map.of("dev", true, "staging", false, "prod", true));
        verify(applicationEvents).publishEvent(new FlagStateChanged(changed, false));
        verify(eventPublisher).publishEnvironmentChange(changed, "dev", true, ACTOR_ID);
        verifyNoMoreInteractions(eventPublisher);
    }

    @Test
    void shouldPublishNothingWhenTheEnvironmentIsAlreadyInTheRequestedState() {
        var flag = booleanFlag(1L, "my-flag", "billing", true);
        when(repository.findByFlagNameForUpdate(WORKSPACE, "my-flag")).thenReturn(Optional.of(flag));

        assertThat(service.setEnvironmentState("my-flag", "prod", true)).isEqualTo(flag);

        verify(repository, never()).save(any());
        verifyNoInteractions(applicationEvents, eventPublisher);
    }

    @Test
    void shouldThrowWhenTheEnvironmentIsUnknown() {
        when(repository.findByFlagNameForUpdate(WORKSPACE, "my-flag"))
                .thenReturn(Optional.of(booleanFlag(1L, "my-flag", "billing", true)));

        assertThatThrownBy(() -> service.setEnvironmentState("my-flag", "prd", true))
                .isInstanceOf(FeatureFlagNotFoundException.class).hasMessageContaining("prd");
        verify(repository, never()).save(any());
    }

    @Test
    void shouldThrowWhenChangingTheEnvironmentOfANonExistentFlag() {
        when(repository.findByFlagNameForUpdate(WORKSPACE, "ghost")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.setEnvironmentState("ghost", "dev", true))
                .isInstanceOf(FeatureFlagNotFoundException.class);
    }

    // ── DELETE ────────────────────────────────────────────────────────────────

    @Test
    void shouldDeleteByKeyAndPublishDeletedEvent() {
        FeatureFlag existing = booleanFlag(1L, "my-flag", "billing", false);
        when(repository.findByFlagName(WORKSPACE, "my-flag")).thenReturn(Optional.of(existing));

        service.delete("my-flag");

        verify(repository).delete(existing);
        verify(applicationEvents).publishEvent(new FlagStateChanged(existing, true));
        verify(eventPublisher).publish(existing, FlagAction.DELETED, ACTOR_ID);
    }

    @Test
    void shouldThrowWhenDeletingNonExistentFlag() {
        when(repository.findByFlagName(WORKSPACE, "ghost")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.delete("ghost"))
                .isInstanceOf(FeatureFlagNotFoundException.class);

        verify(repository, never()).delete(any());
    }

    // ── LIST ──────────────────────────────────────────────────────────────────

    @Test
    void shouldReturnFlagsMatchingServiceFilter() {
        List<FeatureFlag> flags = List.of(
                booleanFlag(1L, "flag-a", "billing", false),
                booleanFlag(2L, "flag-b", "billing", true));
        when(repository.findAll(WORKSPACE, "billing", null, null, null)).thenReturn(flags);

        List<FeatureFlag> result = service.listFlags(new ListFlagsQuery("billing", null, null, null));

        assertThat(result).hasSize(2);
    }

    @Test
    void shouldReturnEmptyListWhenNoFlagsMatch() {
        when(repository.findAll(WORKSPACE, null, "dev", null, null)).thenReturn(List.of());

        assertThat(service.listFlags(new ListFlagsQuery(null, "dev", null, null))).isEmpty();
    }

    // ── EVALUATE ──────────────────────────────────────────────────────────────

    @Test
    void shouldEvaluateBooleanFlagEnabledDirectly() {
        FeatureFlag flag = booleanFlag(1L, "my-flag", "billing", true);
        when(repository.findByFlagName(WORKSPACE, "my-flag")).thenReturn(Optional.of(flag));

        EvaluationResult result = service.evaluate("my-flag",
                EvaluationContext.of("user-1", "prod", Map.of()));

        assertThat(result.enabled()).isTrue();
        assertThat(result.type()).isEqualTo(FlagType.BOOLEAN);
    }

    @Test
    void shouldEvaluateFlagAsDisabledWhenEnvNotConfigured() {
        FeatureFlag flag = FeatureFlag.builder()
                .id(1L).flagName("my-flag").serviceName("billing")
                .type(FlagType.BOOLEAN).environments(Map.of("staging", true)).tags(List.of())
                .enabled(true).build();
        when(repository.findByFlagName(WORKSPACE, "my-flag")).thenReturn(Optional.of(flag));

        EvaluationResult result = service.evaluate("my-flag",
                EvaluationContext.of("user-1", "prod", Map.of()));

        assertThat(result.enabled()).isFalse();
    }

    @Test
    void shouldThrowWhenEvaluatingNonExistentFlag() {
        when(repository.findByFlagName(WORKSPACE, "ghost")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.evaluate("ghost",
                EvaluationContext.of("u1", "prod", Map.of())))
                .isInstanceOf(FeatureFlagNotFoundException.class);
    }

    // ── EVALUATE BATCH ────────────────────────────────────────────────────────

    @Test
    void shouldEvaluateBatchAndReturnResultsKeyedByFlagName() {
        FeatureFlag flagA = booleanFlag(1L, "flag-a", "billing", true);
        FeatureFlag flagB = booleanFlag(2L, "flag-b", "billing", false);
        when(repository.findByFlagNameIn(WORKSPACE, List.of("flag-a", "flag-b")))
                .thenReturn(List.of(flagA, flagB));

        Map<String, EvaluationResult> results = service.evaluateBatch(
                List.of("flag-a", "flag-b"),
                EvaluationContext.of("user-1", "prod", Map.of()));

        assertThat(results).containsKeys("flag-a", "flag-b");
        assertThat(results.get("flag-a").enabled()).isTrue();
        assertThat(results.get("flag-b").enabled()).isFalse();
    }

    // ── GET SERVICES ──────────────────────────────────────────────────────────

    @Test
    void shouldReturnServicesGroupedWithTheirFlags() {
        when(repository.findDistinctServiceNames(WORKSPACE)).thenReturn(List.of("billing", "orders"));
        when(repository.findAll(WORKSPACE, "billing", null, null, null))
                .thenReturn(List.of(booleanFlag(1L, "flag-a", "billing", true)));
        when(repository.findAll(WORKSPACE, "orders", null, null, null))
                .thenReturn(List.of(booleanFlag(2L, "flag-b", "orders", false)));

        List<ServiceInfo> services = service.getServices();

        assertThat(services).hasSize(2);
        assertThat(services).extracting(ServiceInfo::serviceName)
                .containsExactlyInAnyOrder("billing", "orders");
        assertThat(services.stream()
                .filter(s -> s.serviceName().equals("billing"))
                .findFirst().orElseThrow().flags()).hasSize(1);
    }
}
