package com.platform.common.security;

import java.util.ArrayList;
import java.util.List;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/** Authorities are the permission codes plus one ACCESS_ entry for the kind of caller. */
public class ActorAuthentication extends AbstractAuthenticationToken {
    private final transient Actor actor;

    public ActorAuthentication(Actor actor) {
        super(authorities(actor));
        this.actor = actor;
        setAuthenticated(true);
    }

    private static List<GrantedAuthority> authorities(Actor actor) {
        List<GrantedAuthority> list = new ArrayList<>();
        actor.permissions().forEach(p -> list.add(new SimpleGrantedAuthority(p)));
        list.add(new SimpleGrantedAuthority("ACCESS_" + actor.kind()));
        if (actor.kind() != Actor.Kind.CHOOSING && actor.kind() != Actor.Kind.MFA_SETUP) {
            list.add(new SimpleGrantedAuthority("ACCESS_USER"));
        }
        return list;
    }

    @Override
    public Object getCredentials() {
        return "";
    }

    @Override
    public Actor getPrincipal() {
        return actor;
    }
}
