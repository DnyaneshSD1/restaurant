package com.platform.authentication;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.platform.common.security.Actor;
import com.platform.common.security.SecurityProperties;
import com.platform.common.web.ApiException;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.ErrorCode;
import com.platform.user.UserAccount;
import com.platform.user.Users;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1/me")
class MeController {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Me(UUID id, String fullName, String phone, String email, String theme, Experience experience, Set<String> permissions,
              Set<UUID> branchIds, boolean mfaEnabled, String csrfToken) {}

    record Update(@Size(min = 2, max = 120, message = "Enter your name") String fullName, @Pattern(regexp = "LIGHT|DARK|SYSTEM") String theme) {}

    record ConsentInput(@NotBlank @Pattern(regexp = "[A-Z_]{3,40}") String purpose, @NotBlank @Size(max = 20) String noticeVersion, @NotNull Boolean granted) {}

    record MfaCode(@NotNull @Pattern(regexp = "^\\d{6}$", message = "Enter the 6-digit code") String code) {}

    record RecoveryCodes(List<String> codes) {}

    private final Users users;
    private final Sessions sessions;
    private final TwoStep twoStep;
    private final PersonalData data;
    private final TokenDelivery delivery;
    private final SecurityProperties properties;

    MeController(Users users, Sessions sessions, TwoStep twoStep, PersonalData data, TokenDelivery delivery, SecurityProperties properties) {
        this.users = users;
        this.sessions = sessions;
        this.twoStep = twoStep;
        this.data = data;
        this.delivery = delivery;
        this.properties = properties;
    }

    @GetMapping
    ApiResponse<Me> me() {
        Actor a = Actor.current();
        UserAccount u = users.find(a.userId()).orElseThrow(Sessions::signIn);
        Experience e = new Experience(a.kind().name(), a.tenantId(), a.restaurantName(), a.role(), a.homeScreen(), a.permissions(), a.allBranches(), a.branchIds());
        return ApiResponse.ok("OK", new Me(u.id(), u.fullName(), u.phone(), u.email(), u.theme(), e, a.permissions(), a.branchIds(),
                twoStep.enabled(u.id()), properties.csrfToken(a.sessionId())));
    }

    @PatchMapping
    ApiResponse<Me> update(@Valid @RequestBody Update body) {
        users.update(Actor.current().userId(), body.fullName() == null ? null : body.fullName().strip(), body.theme());
        return me();
    }

    @GetMapping("/sessions")
    ApiResponse<List<Sessions.Device>> sessions() {
        Actor a = Actor.current();
        return ApiResponse.ok("OK", sessions.devices(a.userId(), a.sessionId()));
    }

    @DeleteMapping("/sessions/{id}")
    ApiResponse<Void> endSession(@PathVariable UUID id) {
        sessions.end(Actor.current().userId(), id);
        return ApiResponse.ok("Signed out", null);
    }

    @GetMapping("/consents")
    ApiResponse<List<PersonalData.Consent>> consents() {
        return ApiResponse.ok("OK", data.consents(Actor.current().userId()));
    }

    @PostMapping("/consents")
    ApiResponse<PersonalData.Consent> consent(@Valid @RequestBody ConsentInput body) {
        return ApiResponse.ok("Saved", data.record(Actor.current().userId(), body.purpose(), body.noticeVersion(), body.granted()));
    }

    @GetMapping("/data-export")
    ApiResponse<Map<String, JsonNode>> export() {
        return ApiResponse.ok("OK", data.export(Actor.current()));
    }

    @DeleteMapping
    ApiResponse<Void> erase(HttpServletResponse response) {
        data.erase(Actor.current());
        delivery.clear(response);
        return ApiResponse.ok("Your account is erased", null);
    }

    @PostMapping("/mfa")
    ApiResponse<TwoStep.Setup> startMfa() {
        UserAccount u = users.find(Actor.current().userId()).orElseThrow(Sessions::signIn);
        return ApiResponse.ok("OK", twoStep.start(u.id(), u.email() == null ? u.phone() : u.email()));
    }

    @PostMapping("/mfa/confirm")
    ApiResponse<RecoveryCodes> confirmMfa(@Valid @RequestBody MfaCode body) {
        Actor a = Actor.current();
        List<String> codes = twoStep.confirm(a.userId(), body.code());
        sessions.markMfaPassed(a.sessionId());
        return ApiResponse.ok("Two-step sign-in is on", new RecoveryCodes(codes));
    }

    @DeleteMapping("/mfa")
    ApiResponse<Void> stopMfa(@RequestHeader("X-Mfa-Code") String code) {
        Actor a = Actor.current();
        if (users.find(a.userId()).orElseThrow(Sessions::signIn).platformAdmin()) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Super Admin accounts must keep two-step sign-in on.");
        }
        twoStep.stop(a.userId(), code);
        return ApiResponse.ok("Two-step sign-in is off", null);
    }
}
