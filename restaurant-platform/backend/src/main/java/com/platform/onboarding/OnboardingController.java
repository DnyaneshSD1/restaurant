package com.platform.onboarding;

import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.Cursor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class OnboardingController {
    record Decision(@NotNull Boolean approve, @Size(max = 500) String reason) {}

    private final Onboarding onboarding;

    OnboardingController(Onboarding onboarding) {
        this.onboarding = onboarding;
    }

    @PostMapping("/registrations")
    @ResponseStatus(HttpStatus.CREATED)
    ApiResponse<OnboardingCase> register(@Valid @RequestBody Registration body) {
        return ApiResponse.ok("Registration received", onboarding.register(Actor.current(), body));
    }

    @GetMapping("/registrations/{id}")
    ApiResponse<OnboardingCase> find(@PathVariable UUID id) {
        return ApiResponse.ok("OK", onboarding.find(Actor.current(), id));
    }

    @GetMapping("/admin/registrations")
    ApiResponse<List<OnboardingCase>> list(@RequestParam(required = false) @Pattern(regexp = "SUBMITTED|APPROVED|REJECTED") String status,
                                            @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        return onboarding.list(status, Cursor.parse(cursor, Cursor.OLDEST), Cursor.limit(limit));
    }

    @PostMapping("/admin/registrations/{id}/decision")
    ApiResponse<OnboardingCase> decide(@PathVariable UUID id, @Valid @RequestBody Decision body) {
        if (!body.approve() && (body.reason() == null || body.reason().strip().length() < 3)) {
            throw ApiException.field("reason", "Tell the owner why.");
        }
        return ApiResponse.ok("Saved", onboarding.decide(id, body.approve(), body.reason(), Actor.current().userId()));
    }

    @PostMapping("/admin/restaurants")
    @ResponseStatus(HttpStatus.CREATED)
    ApiResponse<OnboardingCase> create(@Valid @RequestBody Registration body) {
        return ApiResponse.ok("Restaurant created. The owner has been invited.", onboarding.create(body, Actor.current().userId()));
    }
}
