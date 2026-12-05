package com.fincore.identity;

import com.fincore.common.Actor;
import java.util.List;
import org.springframework.security.oauth2.jwt.Jwt;

public final class Principals {
    private Principals() {}

    public static Actor actor(Jwt jwt) {
        List<String> roles = jwt.getClaimAsStringList("roles");
        return new Actor(Long.parseLong(jwt.getSubject()), roles == null || roles.isEmpty() ? "CUSTOMER" : roles.get(0));
    }
}
