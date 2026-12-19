package cassio.featureflags.application.port.out;

import cassio.featureflags.domain.FeatureFlag;

import java.util.List;
import java.util.UUID;

public interface FlagStateStore {

    void save(FeatureFlag flag);

    void remove(FeatureFlag flag);

    void replaceAll(List<FeatureFlag> flags);

    void grantReadAccess(UUID workspaceId);
}
