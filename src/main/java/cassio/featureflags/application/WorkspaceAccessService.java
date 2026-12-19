package cassio.featureflags.application;

import cassio.featureflags.application.port.in.WorkspaceAccessUseCase;
import cassio.featureflags.application.port.out.FlagStateStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class WorkspaceAccessService implements WorkspaceAccessUseCase {

    private final FlagStateStore flagStateStore;

    @Override
    public void grantReadAccess(UUID workspaceId) {
        flagStateStore.grantReadAccess(workspaceId);
    }
}
