package com.platform.authentication;

import com.platform.authentication.SignInResult.Next;
import com.platform.common.security.AccessTokens;
import com.platform.common.security.Actor;
import com.platform.common.security.RateLimiter;
import com.platform.common.security.SecurityProperties;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.user.UserAccount;
import com.platform.user.Users;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/** Every way in ends here, so the rules about two-step sign-in and choosing a place exist once. */
@Service
public class SignIns {
    private static final Duration WINDOW = Duration.ofMinutes(15);
    private final Users users;
    private final Passwords passwords;
    private final OneTimeCodes codes;
    private final TwoStep twoStep;
    private final Sessions sessions;
    private final StaffExperiences staff;
    private final RateLimiter limits;
    private final StringRedisTemplate redis;
    private final SecurityProperties properties;
    /** Password attempts allowed from one address per window. A whole restaurant may share one address. */
    private final int perAddress;

    SignIns(Users users, Passwords passwords, OneTimeCodes codes, TwoStep twoStep, Sessions sessions, StaffExperiences staff,
            RateLimiter limits, StringRedisTemplate redis, SecurityProperties properties,
            @org.springframework.beans.factory.annotation.Value("${platform.security.sign-ins-per-address:60}") int perAddress) {
        this.perAddress = perAddress;
        this.users = users;
        this.passwords = passwords;
        this.codes = codes;
        this.twoStep = twoStep;
        this.sessions = sessions;
        this.staff = staff;
        this.limits = limits;
        this.redis = redis;
        this.properties = properties;
    }

    SignInResult withCode(String phone, String code, Client client) {
        codes.verify(phone, code, client.ip());
        return proceed(users.findOrCreateByVerifiedPhone(phone), Proof.CODE, client);
    }

    SignInResult withEmail(String email, String password, Client client) {
        String name = email.toLowerCase(Locale.ROOT);
        return withPassword(name, users.findByEmail(name).orElse(null), password, Proof.PASSWORD, client, "That email and password do not match.");
    }

    SignInResult withStaffPassword(String phone, String password, Client client) {
        return withPassword(phone, users.findByPhone(phone).orElse(null), password, Proof.STAFF_PASSWORD, client, "That number and password do not match.");
    }

    private SignInResult withPassword(String name, UserAccount user, String password, Proof proof, Client client, String refusal) {
        limits.check("password-ip", client.ip(), perAddress, WINDOW);
        limits.check("password", name, 10, WINDOW);
        boolean right = passwords.matches(user == null ? null : user.id(), password);
        // Someone without a job gets the same answer as a wrong password.
        if (!right || !user.active() || (proof == Proof.STAFF_PASSWORD && staff.of(user.id()).isEmpty())) {
            throw new ApiException(ErrorCode.UNAUTHENTICATED, refusal);
        }
        limits.clear("password", name);
        return proceed(user, proof, client);
    }

    /** For callers that have just verified the person another way, such as an invitation link. */
    public SignInResult proceed(UserAccount user, Proof proof, Client client) {
        if (!user.active()) {
            throw new ApiException(ErrorCode.UNAUTHENTICATED, "This account cannot sign in. Please contact support.");
        }
        List<Experience> places = places(user, proof);
        if (twoStep.enabled(user.id()) && places.stream().anyMatch(p -> !"CUSTOMER".equals(p.kind()))) {
            UUID challenge = UUID.randomUUID();
            redis.opsForValue().set("mfa:" + challenge, user.id() + "|" + proof, Duration.ofMinutes(5));
            return new SignInResult(Next.MFA, challenge, null, null, null, null, null, null);
        }
        return open(user, proof, false, places, client);
    }

    SignInResult withSecondStep(UUID challenge, String code, Client client) {
        String saved = redis.opsForValue().get("mfa:" + challenge);
        if (saved == null) {
            throw new ApiException(ErrorCode.UNAUTHENTICATED, "That took too long. Please sign in again.");
        }
        String[] parts = saved.split("\\|");
        UserAccount user = users.find(UUID.fromString(parts[0])).orElseThrow(Sessions::signIn);
        twoStep.check(user.id(), code);
        // Whoever deletes it first continues, so one challenge opens one session.
        if (!Boolean.TRUE.equals(redis.delete("mfa:" + challenge))) {
            throw Sessions.signIn();
        }
        Proof proof = Proof.valueOf(parts[1]);
        return open(user, proof, true, places(user, proof), client);
    }

    private SignInResult open(UserAccount user, Proof proof, boolean mfaPassed, List<Experience> places, Client client) {
        if (places.contains(Experience.PLATFORM) && !mfaPassed) {
            return result(Next.MFA_SETUP, sessions.open(user.id(), Actor.Kind.MFA_SETUP, null, proof, false, client.device()), null, null);
        }
        if (places.size() == 1) {
            Experience only = places.getFirst();
            return result(Next.SIGNED_IN, sessions.open(user.id(), Actor.Kind.valueOf(only.kind()), only, proof, mfaPassed, client.device()), only, null);
        }
        return result(Next.CHOOSE_EXPERIENCE, sessions.open(user.id(), Actor.Kind.CHOOSING, null, proof, mfaPassed, client.device()), null, places);
    }

    /** Finishes a sign-in that had several answers, or switches place later. */
    SignInResult choose(Actor actor, String kind, UUID tenantId) {
        Sessions.Row session = sessions.load(actor.sessionId());
        UserAccount user = users.find(actor.userId()).filter(UserAccount::active).orElseThrow(Sessions::signIn);
        Experience chosen = places(user, session.proof()).stream()
                .filter(p -> p.kind().equals(kind) && Objects.equals(p.tenantId(), "STAFF".equals(kind) ? tenantId : null)).findFirst()
                .orElseThrow(() -> new ApiException(ErrorCode.FORBIDDEN, "You do not have access to that."));
        boolean needsMfa = chosen == Experience.PLATFORM || (!"CUSTOMER".equals(kind) && twoStep.enabled(user.id()));
        if (needsMfa && !session.mfaPassed()) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Sign in again with your authenticator code to open this.");
        }
        return result(Next.SIGNED_IN, sessions.move(session.id(), user.id(), chosen), chosen, null);
    }

    /** Looks the place up again, so a changed role or a suspended restaurant takes effect here. */
    SignInResult refresh(String token) {
        Sessions.Refreshed r = sessions.refresh(token);
        Sessions.Row s = r.row();
        UserAccount user = users.find(s.userId()).filter(UserAccount::active).orElseThrow(Sessions::signIn);
        Experience place = switch (s.kind()) {
            case CHOOSING, MFA_SETUP -> null;
            case CUSTOMER -> Experience.CUSTOMER;
            default -> places(user, s.proof()).stream().filter(p -> p.kind().equals(s.kind().name()) && Objects.equals(p.tenantId(), s.tenantId())).findFirst()
                    .orElseThrow(Sessions::signIn);
        };
        return result(Next.SIGNED_IN, new Sessions.Tokens(s.id(), sessions.access(s.id(), user.id(), s.kind(), place), r.newRefresh()), place, null);
    }

    private List<Experience> places(UserAccount user, Proof proof) {
        if (user.platformAdmin() && proof == Proof.PASSWORD) {
            return List.of(Experience.PLATFORM);
        }
        List<Experience> places = new ArrayList<>(staff.of(user.id()));
        if (proof == Proof.CODE || places.isEmpty()) {
            places.add(Experience.CUSTOMER);
        }
        return places;
    }

    private SignInResult result(Next next, Sessions.Tokens t, Experience place, List<Experience> choices) {
        return new SignInResult(next, null, choices, place, t.access(), t.refresh(), (int) AccessTokens.LIFETIME.toSeconds(), properties.csrfToken(t.sessionId()));
    }
}
