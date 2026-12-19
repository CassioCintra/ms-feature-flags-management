package cassio.featureflags.adapter.in.web;

import cassio.featureflags.application.port.in.WorkspaceAccessUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@Slf4j
@Hidden
@RestController
@RequiredArgsConstructor
public class WorkspaceAccessController {

    private final WorkspaceAccessUseCase useCase;

    @PutMapping("/internal/workspaces/{workspaceId}/read-access")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void grantReadAccess(@PathVariable UUID workspaceId) {
        log.info("Granting read access to the flags [workspaceId={}]", workspaceId);
        useCase.grantReadAccess(workspaceId);
    }
}
