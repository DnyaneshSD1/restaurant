package com.platform.authentication;

import com.platform.common.security.Actor;
import com.platform.common.web.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Locale;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
class SignInController {
    private static final String MOBILE = "^\\+91[6-9]\\d{9}$";
    private static final String MOBILE_HELP = "Enter a 10-digit Indian mobile number";

    record CodeRequest(@NotNull @Pattern(regexp = MOBILE, message = MOBILE_HELP) String phone, @NotNull Purpose purpose) {}

    enum Purpose { SIGN_IN, VERIFY_PHONE }

    record CodeSent(int expiresInSeconds, int resendInSeconds) {}

    record CodeVerify(@NotNull @Pattern(regexp = MOBILE, message = MOBILE_HELP) String phone, @NotNull @Pattern(regexp = "^\\d{6}$", message = "Enter the 6-digit code") String code) {}

    record EmailSignIn(@NotBlank @Email(message = "Enter a valid email address") @Size(max = 254) String email, @NotBlank @Size(max = 128) String password) {}

    record StaffSignIn(@NotNull @Pattern(regexp = MOBILE, message = MOBILE_HELP) String phone, @NotBlank @Size(max = 128) String password) {}

    record MfaVerify(@NotNull UUID challengeId, @NotBlank @Size(max = 40) String code) {}

    record Choice(@NotNull @Pattern(regexp = "CUSTOMER|STAFF|PLATFORM") String kind, UUID tenantId) {}

    record Refresh(String refreshToken) {}

    record ResetRequest(@NotBlank @Email(message = "Enter a valid email address") @Size(max = 254) String email) {}

    record ResetConfirm(@NotBlank @Size(max = 100) String token, @NotNull String newPassword) {}

    private final SignIns signIns;
    private final OneTimeCodes codes;
    private final PasswordResets resets;
    private final Sessions sessions;
    private final TokenDelivery delivery;

    SignInController(SignIns signIns, OneTimeCodes codes, PasswordResets resets, Sessions sessions, TokenDelivery delivery) {
        this.signIns = signIns;
        this.codes = codes;
        this.resets = resets;
        this.sessions = sessions;
        this.delivery = delivery;
    }

    @PostMapping("/codes")
    ApiResponse<CodeSent> requestCode(@Valid @RequestBody CodeRequest body, HttpServletRequest request) {
        return ApiResponse.ok("Code sent", new CodeSent(codes.send(body.phone(), Client.of(request).ip()), OneTimeCodes.RESEND_SECONDS));
    }

    @PostMapping("/codes/verify")
    ApiResponse<SignInResult> verifyCode(@Valid @RequestBody CodeVerify body, HttpServletRequest request, HttpServletResponse response) {
        Client client = Client.of(request);
        return delivery.deliver(signIns.withCode(body.phone(), body.code(), client), client, response);
    }

    @PostMapping("/email")
    ApiResponse<SignInResult> email(@Valid @RequestBody EmailSignIn body, HttpServletRequest request, HttpServletResponse response) {
        Client client = Client.of(request);
        return delivery.deliver(signIns.withEmail(body.email(), body.password(), client), client, response);
    }

    @PostMapping("/staff")
    ApiResponse<SignInResult> staff(@Valid @RequestBody StaffSignIn body, HttpServletRequest request, HttpServletResponse response) {
        Client client = Client.of(request);
        return delivery.deliver(signIns.withStaffPassword(body.phone(), body.password(), client), client, response);
    }

    @PostMapping("/mfa")
    ApiResponse<SignInResult> mfa(@Valid @RequestBody MfaVerify body, HttpServletRequest request, HttpServletResponse response) {
        Client client = Client.of(request);
        return delivery.deliver(signIns.withSecondStep(body.challengeId(), body.code(), client), client, response);
    }

    @PostMapping("/experience")
    ApiResponse<SignInResult> choose(@Valid @RequestBody Choice body, HttpServletRequest request, HttpServletResponse response) {
        return delivery.deliver(signIns.choose(Actor.current(), body.kind(), body.tenantId()), Client.of(request), response);
    }

    @PostMapping("/refresh")
    ApiResponse<SignInResult> refresh(@RequestBody Refresh body, HttpServletRequest request, HttpServletResponse response) {
        return delivery.deliver(signIns.refresh(delivery.refreshToken(request, body.refreshToken())), Client.of(request), response);
    }

    /** Works with the refresh token alone, so it succeeds even when the access token has just expired. */
    @PostMapping("/sign-out")
    ApiResponse<Void> signOut(@RequestBody(required = false) Refresh body, HttpServletRequest request, HttpServletResponse response) {
        String token = delivery.refreshToken(request, body == null ? null : body.refreshToken());
        if (token != null) {
            sessions.endByRefreshToken(token);
        }
        delivery.clear(response);
        return ApiResponse.ok("Signed out", null);
    }

    @PostMapping("/password-reset")
    ApiResponse<Void> requestReset(@Valid @RequestBody ResetRequest body, HttpServletRequest request) {
        resets.request(body.email().toLowerCase(Locale.ROOT), Client.of(request).ip());
        return ApiResponse.ok("If that address has an account, a link is on its way.", null);
    }

    @PostMapping("/password-reset/confirm")
    ApiResponse<Void> confirmReset(@Valid @RequestBody ResetConfirm body) {
        resets.confirm(body.token(), body.newPassword());
        return ApiResponse.ok("Password changed", null);
    }
}
