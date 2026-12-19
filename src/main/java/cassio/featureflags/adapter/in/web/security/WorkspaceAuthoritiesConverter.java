package cassio.featureflags.adapter.in.web.security;

import cassio.featureflags.domain.WorkspaceRole;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;

import java.util.Arrays;
import java.util.Collection;
import java.util.stream.Stream;

public class WorkspaceAuthoritiesConverter implements Converter<Jwt, Collection<GrantedAuthority>> {

    private static final String ROLE_CLAIM = "role";

    private final JwtGrantedAuthoritiesConverter scopes = new JwtGrantedAuthoritiesConverter();

    @Override
    public Collection<GrantedAuthority> convert(Jwt jwt) {
        return Stream.concat(scopes.convert(jwt).stream(), roleOf(jwt)).toList();
    }

    private static Stream<GrantedAuthority> roleOf(Jwt jwt) {
        return Arrays.stream(WorkspaceRole.values())
                .filter(role -> role.name().equals(jwt.getClaimAsString(ROLE_CLAIM)))
                .map(role -> new SimpleGrantedAuthority("ROLE_" + role.name()));
    }
}
