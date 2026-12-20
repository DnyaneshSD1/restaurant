package com.platform.employee;

import com.platform.authentication.Client;
import com.platform.authentication.SignInResult;
import com.platform.authentication.TokenDelivery;
import com.platform.common.web.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class InvitationController {
    record Accept(@NotBlank @Size(max = 100) String token, @NotBlank @Size(min = 2, max = 120, message = "Enter your name") String fullName, @NotNull String password) {}

    private final Invitations invitations;
    private final TokenDelivery delivery;

    InvitationController(Invitations invitations, TokenDelivery delivery) {
        this.invitations = invitations;
        this.delivery = delivery;
    }

    @PostMapping("/api/v1/invitations/accept")
    ApiResponse<SignInResult> accept(@Valid @RequestBody Accept body, HttpServletRequest request, HttpServletResponse response) {
        Client client = Client.of(request);
        return delivery.deliver(invitations.accept(body.token(), body.fullName(), body.password(), client), client, response);
    }
}
