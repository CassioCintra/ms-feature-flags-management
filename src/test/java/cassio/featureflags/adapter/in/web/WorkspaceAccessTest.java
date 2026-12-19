package cassio.featureflags.adapter.in.web;

import cassio.featureflags.TestcontainersConfiguration;
import cassio.featureflags.application.port.out.FlagStateStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
class WorkspaceAccessTest {

    private final UUID workspace = UUID.randomUUID();

    @Autowired MockMvc mockMvc;
    @MockitoBean FlagStateStore flagStateStore;
    @MockitoBean JwtDecoder jwtDecoder;

    private void givenTokenWithScope(String scope) {
        when(jwtDecoder.decode("token")).thenReturn(Jwt.withTokenValue("token").header("alg", "none")
                .subject("caller")
                .claim("scope", List.of(scope))
                .claim("workspace_id", workspace.toString())
                .claim("role", "ADMIN")
                .build());
    }

    @Test
    void shouldGrantReadAccessToAWorkspaceWithoutFlags() throws Exception {
        when(jwtDecoder.decode("token")).thenReturn(Jwt.withTokenValue("token").header("alg", "none")
                .subject("ms-workspace-management").claim("scope", List.of("applications:manage")).build());

        mockMvc.perform(put("/internal/workspaces/{id}/read-access", workspace).header("Authorization", "Bearer token"))
                .andExpect(status().isNoContent());

        verify(flagStateStore).grantReadAccess(workspace);
    }

    @ParameterizedTest
    @ValueSource(strings = {"flags:read", "openid"})
    void shouldRejectPeopleAndApplications(String scope) throws Exception {
        givenTokenWithScope(scope);

        mockMvc.perform(put("/internal/workspaces/{id}/read-access", workspace).header("Authorization", "Bearer token"))
                .andExpect(status().isForbidden());

        verify(flagStateStore, never()).grantReadAccess(any());
    }

    @Test
    void shouldNotOpenTheOtherRoutesToTheInternalScope() throws Exception {
        when(jwtDecoder.decode("token")).thenReturn(Jwt.withTokenValue("token").header("alg", "none")
                .subject("ms-workspace-management").claim("scope", List.of("applications:manage")).build());

        mockMvc.perform(get("/flags").header("Authorization", "Bearer token")).andExpect(status().isForbidden());
    }
}
