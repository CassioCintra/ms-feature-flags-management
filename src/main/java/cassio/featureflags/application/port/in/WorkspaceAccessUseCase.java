package cassio.featureflags.application.port.in;

import java.util.UUID;

public interface WorkspaceAccessUseCase {

    void grantReadAccess(UUID workspaceId);
}
