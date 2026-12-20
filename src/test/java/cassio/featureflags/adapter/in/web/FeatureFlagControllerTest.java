package cassio.featureflags.adapter.in.web;

import cassio.featureflags.adapter.in.web.config.MethodSecurityConfig;
import cassio.featureflags.adapter.in.web.config.SecurityConfig;
import cassio.featureflags.adapter.in.web.filter.CorrelatorFilter;
import cassio.featureflags.adapter.in.web.request.CreateFlagRequest;
import cassio.featureflags.adapter.in.web.request.EvaluateBatchRequest;
import cassio.featureflags.adapter.in.web.request.PatchFlagRequest;
import cassio.featureflags.adapter.in.web.security.MinimumRole;
import cassio.featureflags.application.port.in.FeatureFlagUseCase;
import cassio.featureflags.application.port.in.FeatureFlagUseCase.ServiceInfo;
import cassio.featureflags.domain.EvaluationResult;
import cassio.featureflags.domain.FeatureFlag;
import cassio.featureflags.domain.FlagType;
import cassio.featureflags.domain.exception.ExpirationInThePastException;
import cassio.featureflags.domain.exception.FeatureFlagAlreadyExistsException;
import cassio.featureflags.domain.exception.FeatureFlagNotFoundException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(FeatureFlagController.class)
@Import({SecurityConfig.class, MethodSecurityConfig.class, GlobalExceptionHandler.class, CorrelatorFilter.class})
class FeatureFlagControllerTest {

    private static final UUID WORKSPACE = UUID.fromString("7a1c0e2e-4d5b-4c8e-9f10-2b3c4d5e6f70");

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private CorrelatorFilter correlatorFilter;

    @Autowired
    private MockMvc anonymousMockMvc;

    private MockMvc mockMvc;

    @BeforeEach
    void authenticateWithWorkspace() {
        givenToken("editor", "EDITOR");
        mockMvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(correlatorFilter)
                .apply(springSecurity())
                .defaultRequest(get("/").header("Authorization", "Bearer editor"))
                .build();
    }

    private void givenToken(String value, String role) {
        var token = Jwt.withTokenValue(value).header("alg", "none").subject("ana")
                .claim("workspace_id", WORKSPACE.toString());
        if (role != null) token.claim("role", role);
        when(jwtDecoder.decode(value)).thenReturn(token.build());
    }

    private static Stream<MockHttpServletRequestBuilder> writeRequests() {
        return Stream.of(
                post("/flags").contentType(MediaType.APPLICATION_JSON).content("{\"flagName\":\"f\",\"serviceName\":\"s\",\"type\":\"BOOLEAN\"}"),
                patch("/flags/f").contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"),
                put("/flags/f/environments/dev").contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"),
                delete("/flags/f"));
    }

    private final ObjectMapper objectMapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @MockitoBean
    private FeatureFlagUseCase useCase;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    private FeatureFlag flag(Long id, String name, String svc, FlagType type, boolean enabled) {
        return FeatureFlag.builder()
                .id(id).flagName(name).serviceName(svc)
                .type(type).environments(Map.of("prod", true)).tags(List.of())
                .enabled(enabled).build();
    }

    // ── POST /flags ───────────────────────────────────────────────────────────

    @Test
    void shouldCreateFlagAndReturn201() throws Exception {
        when(useCase.create(any())).thenReturn(flag(1L, "my-flag", "billing", FlagType.BOOLEAN, false));

        mockMvc.perform(post("/flags")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new CreateFlagRequest("my-flag", "billing", FlagType.BOOLEAN, null,
                                        Map.of("prod", true), List.of(), null, null))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.flagName").value("my-flag"))
                .andExpect(jsonPath("$.type").value("BOOLEAN"))
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(header().exists(CorrelatorFilter.HEADER));
    }

    @Test
    void shouldReturn409WhenCreatingDuplicateFlag() throws Exception {
        when(useCase.create(any())).thenThrow(FeatureFlagAlreadyExistsException.alreadyExists("dup"));

        mockMvc.perform(post("/flags")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new CreateFlagRequest("dup", "svc", FlagType.BOOLEAN, null,
                                        Map.of(), List.of(), null, null))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));
    }

    @Test
    void shouldReturn400WhenTheExpirationHasAlreadyPassed() throws Exception {
        when(useCase.create(any())).thenThrow(new ExpirationInThePastException());

        mockMvc.perform(post("/flags")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"flagName": "old", "serviceName": "svc", "expiresAt": "2020-01-01"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("The expiration date has already passed."));
    }

    // ── GET /flags ────────────────────────────────────────────────────────────

    @Test
    void shouldListFlagsWithFilters() throws Exception {
        when(useCase.listFlags(any())).thenReturn(List.of(
                flag(1L, "flag-a", "billing", FlagType.BOOLEAN, false),
                flag(2L, "flag-b", "billing", FlagType.ROLLOUT, true)));

        mockMvc.perform(get("/flags").param("service", "billing"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].flagName").value("flag-a"))
                .andExpect(jsonPath("$[1].type").value("ROLLOUT"));
    }

    @Test
    void shouldReturnEmptyListWhenNoFlagsMatch() throws Exception {
        when(useCase.listFlags(any())).thenReturn(List.of());

        mockMvc.perform(get("/flags").param("env", "dev"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    // ── PATCH /flags/{key} ────────────────────────────────────────────────────

    @Test
    void shouldPatchFlagAndReturn200() throws Exception {
        when(useCase.patch(eq("my-flag"), any()))
                .thenReturn(flag(1L, "my-flag", "billing", FlagType.ROLLOUT, true));

        mockMvc.perform(patch("/flags/my-flag")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new PatchFlagRequest(FlagType.ROLLOUT, 50, null, null, null, null, true))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("ROLLOUT"))
                .andExpect(jsonPath("$.enabled").value(true));
    }

    @Test
    void shouldReturn404WhenPatchingNonExistentFlag() throws Exception {
        when(useCase.patch(eq("ghost"), any())).thenThrow(FeatureFlagNotFoundException.notFound("ghost"));

        mockMvc.perform(patch("/flags/ghost")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new PatchFlagRequest(null, null, null, null, null, null, true))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    // ── DELETE /flags/{key} ───────────────────────────────────────────────────

    @Test
    void shouldDeleteFlagAndReturn204() throws Exception {
        doNothing().when(useCase).delete("my-flag");

        mockMvc.perform(delete("/flags/my-flag"))
                .andExpect(status().isNoContent());
    }

    @Test
    void shouldReturn404WhenDeletingNonExistentFlag() throws Exception {
        doThrow(FeatureFlagNotFoundException.notFound("ghost")).when(useCase).delete("ghost");

        mockMvc.perform(delete("/flags/ghost"))
                .andExpect(status().isNotFound());
    }

    // ── GET /flags/{key}/evaluate ─────────────────────────────────────────────

    @Test
    void shouldEvaluateFlagAndReturn200() throws Exception {
        when(useCase.evaluate(eq("my-flag"), any()))
                .thenReturn(new EvaluationResult("my-flag", true, FlagType.BOOLEAN, null));

        mockMvc.perform(get("/flags/my-flag/evaluate")
                        .param("userId", "user-1")
                        .param("env", "prod"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.flagName").value("my-flag"))
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.type").value("BOOLEAN"));
    }

    @Test
    void shouldReturn404WhenEvaluatingNonExistentFlag() throws Exception {
        when(useCase.evaluate(eq("ghost"), any())).thenThrow(FeatureFlagNotFoundException.notFound("ghost"));

        mockMvc.perform(get("/flags/ghost/evaluate").param("userId", "u1").param("env", "prod"))
                .andExpect(status().isNotFound());
    }

    // ── POST /flags/evaluate-batch ────────────────────────────────────────────

    @Test
    void shouldEvaluateBatchAndReturnResults() throws Exception {
        when(useCase.evaluateBatch(any(), any())).thenReturn(Map.of(
                "flag-a", new EvaluationResult("flag-a", true,  FlagType.BOOLEAN, null),
                "flag-b", new EvaluationResult("flag-b", false, FlagType.ROLLOUT, 30)));

        mockMvc.perform(post("/flags/evaluate-batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new EvaluateBatchRequest(List.of("flag-a", "flag-b"), "user-1", "prod", Map.of()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.['flag-a'].enabled").value(true))
                .andExpect(jsonPath("$.['flag-b'].enabled").value(false));
    }

    // ── GET /services ─────────────────────────────────────────────────────────

    @Test
    void shouldReturnServicesWithTheirFlags() throws Exception {
        when(useCase.getServices()).thenReturn(List.of(
                new ServiceInfo("billing", List.of(flag(1L, "flag-a", "billing", FlagType.BOOLEAN, true))),
                new ServiceInfo("orders",  List.of(flag(2L, "flag-b", "orders",  FlagType.ROLLOUT,  false)))));

        mockMvc.perform(get("/services"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].serviceName").value("billing"))
                .andExpect(jsonPath("$[0].flags[0].flagName").value("flag-a"))
                .andExpect(jsonPath("$[1].serviceName").value("orders"));
    }

    // ── Correlator ────────────────────────────────────────────────────────────

    @Test
    void shouldReuseCorrelatorFromRequestHeader() throws Exception {
        when(useCase.create(any())).thenReturn(flag(1L, "my-flag", "billing", FlagType.BOOLEAN, false));

        mockMvc.perform(post("/flags")
                        .header(CorrelatorFilter.HEADER, "my-custom-correlator")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new CreateFlagRequest("my-flag", "billing", FlagType.BOOLEAN, null,
                                        Map.of(), List.of(), null, null))))
                .andExpect(status().isCreated())
                .andExpect(header().string(CorrelatorFilter.HEADER, "my-custom-correlator"));
    }

    // ── Workspace ─────────────────────────────────────────────────────────────

    @Test
    void shouldReturn401WithoutToken() throws Exception {
        anonymousMockMvc.perform(get("/flags"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(useCase);
    }

    @Test
    void shouldReturn403WhenTheTokenHasNoWorkspace() throws Exception {
        anonymousMockMvc.perform(get("/flags").with(jwt()))
                .andExpect(status().isForbidden());

        verifyNoInteractions(useCase);
    }

    @Test
    void shouldReturn403WhenTheWorkspaceIsNotAUuid() throws Exception {
        anonymousMockMvc.perform(get("/flags").with(jwt().jwt(token -> token.claim("workspace_id", "acme"))))
                .andExpect(status().isForbidden());

        verifyNoInteractions(useCase);
    }

    // ── Papéis ────────────────────────────────────────────────────────────────

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"VIEWER", "OWNER"})
    void shouldReturn403WhenChangingFlagsWithoutTheEditorRole(String role) throws Exception {
        givenToken("reader", role);

        for (var request : writeRequests().toList()) {
            anonymousMockMvc.perform(request.header("Authorization", "Bearer reader"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.status").value(403));
        }

        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @ValueSource(strings = {"EDITOR", "ADMIN"})
    void shouldAllowEditorsAndAdminsToDeleteFlags(String role) throws Exception {
        givenToken("writer", role);

        anonymousMockMvc.perform(delete("/flags/f").header("Authorization", "Bearer writer"))
                .andExpect(status().isNoContent());

        verify(useCase).delete("f");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "VIEWER")
    void shouldAllowReadingAndEvaluatingWithoutTheEditorRole(String role) throws Exception {
        givenToken("reader", role);
        when(useCase.evaluateBatch(any(), any())).thenReturn(Map.of());

        anonymousMockMvc.perform(get("/flags").header("Authorization", "Bearer reader")).andExpect(status().isOk());
        anonymousMockMvc.perform(get("/services").header("Authorization", "Bearer reader")).andExpect(status().isOk());
        anonymousMockMvc.perform(post("/flags/evaluate-batch").header("Authorization", "Bearer reader")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"keys\":[\"f\"],\"userId\":\"u\",\"env\":\"prod\",\"attributes\":{}}"))
                .andExpect(status().isOk());
    }

    @Test
    void shouldDeclareMinimumRoleOnEveryWriteRoute() {
        var unprotected = mappings.getHandlerMethods().entrySet().stream()
                .filter(route -> route.getValue().getBeanType() == FeatureFlagController.class)
                .filter(route -> !route.getKey().getMethodsCondition().getMethods().equals(Set.of(RequestMethod.GET)))
                .filter(route -> !route.getValue().hasMethodAnnotation(MinimumRole.class))
                .flatMap(route -> route.getKey().getPatternValues().stream())
                .toList();

        assertThat(unprotected).containsExactly("/flags/evaluate-batch");
    }

    // ── Request errors ────────────────────────────────────────────────────────

    @Test
    void shouldReturn400WhenTheBodyIsMalformed() throws Exception {
        mockMvc.perform(post("/flags").contentType(MediaType.APPLICATION_JSON).content("{x"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        verifyNoInteractions(useCase);
    }

    @Test
    void shouldReturn404ForAnUnknownPath() throws Exception {
        mockMvc.perform(get("/unknown"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void shouldReturn405ForAnUnsupportedMethod() throws Exception {
        mockMvc.perform(put("/flags"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.status").value(405));
    }

    @Test
    void shouldChangeTheStateOfOneEnvironment() throws Exception {
        when(useCase.setEnvironmentState("my-flag", "dev", false))
                .thenReturn(flag(1L, "my-flag", "billing", FlagType.BOOLEAN, true));

        mockMvc.perform(put("/flags/my-flag/environments/dev")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.flagName").value("my-flag"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"enabled\":null}"})
    void shouldReturn400WhenTheEnvironmentStateIsMissing(String body) throws Exception {
        mockMvc.perform(put("/flags/my-flag/environments/dev").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(useCase);
    }
}
