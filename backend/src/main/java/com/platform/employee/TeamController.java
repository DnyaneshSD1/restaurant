package com.platform.employee;

import com.platform.common.security.Actor;
import com.platform.common.web.ApiResponse;
import com.platform.subscription.RequiresFeature;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@RequiresFeature("staff.roles")
class TeamController {
    record InviteInput(@Pattern(regexp = "^\\+91[6-9]\\d{9}$", message = "Enter a 10-digit Indian mobile number") String phone, @Email(message = "Enter a valid email address") @Size(max = 254) String email,
                       @NotNull(message = "Choose a role") UUID roleId, @NotNull List<@NotNull UUID> branchIds) {}

    record MemberInput(UUID roleId, List<@NotNull UUID> branchIds, @Pattern(regexp = "ACTIVE|DEACTIVATED") String status, List<@NotNull String> grants, List<@NotNull String> denials, @NotNull Integer version) {}

    record RoleInput(@NotBlank(message = "Enter a name") @Size(max = 40) String name, @NotNull @Pattern(regexp = "PORTAL|WAITER|KITCHEN|TILL|DELIVERY") String homeScreen, boolean allBranches, @NotNull List<@NotNull String> permissions) {}

    private final Team team;

    TeamController(Team team) {
        this.team = team;
    }

    @GetMapping("/members")
    @PreAuthorize("hasAuthority('member.view')")
    ApiResponse<List<Team.Member>> members() {
        return ApiResponse.ok("OK", team.members(Actor.current()));
    }

    @PatchMapping("/members/{id}")
    @PreAuthorize("hasAuthority('member.invite')")
    ApiResponse<Team.Member> update(@PathVariable UUID id, @Valid @RequestBody MemberInput b) {
        return ApiResponse.ok("Saved", team.update(Actor.current(), id, new Team.Change(b.roleId(), b.branchIds(), b.status(), b.grants(), b.denials(), b.version())));
    }

    @PostMapping("/members/{id}/password-reset")
    @PreAuthorize("hasAuthority('member.invite')")
    ApiResponse<Void> resetPassword(@PathVariable UUID id) {
        team.resetPassword(Actor.current(), id);
        return ApiResponse.ok("A link is on its way", null);
    }

    @GetMapping("/invitations")
    @PreAuthorize("hasAuthority('member.view')")
    ApiResponse<List<Team.Invitation>> invitations() {
        return ApiResponse.ok("OK", team.invitations(Actor.current()));
    }

    @PostMapping("/invitations")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('member.invite')")
    ApiResponse<Team.Invitation> invite(@Valid @RequestBody InviteInput b) {
        return ApiResponse.ok("Invitation sent", team.invite(Actor.current(), b.phone(), b.email(), b.roleId(), b.branchIds()));
    }

    @DeleteMapping("/invitations/{id}")
    @PreAuthorize("hasAuthority('member.invite')")
    ApiResponse<Void> revoke(@PathVariable UUID id) {
        team.revoke(Actor.current(), id);
        return ApiResponse.ok("Invitation cancelled", null);
    }

    @GetMapping("/roles")
    @PreAuthorize("hasAuthority('member.view')")
    ApiResponse<List<Team.Role>> roles() {
        return ApiResponse.ok("OK", team.roles(Actor.current()));
    }

    @PostMapping("/roles")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('role.manage')")
    ApiResponse<Team.Role> createRole(@Valid @RequestBody RoleInput b) {
        return ApiResponse.ok("Role created", team.saveRole(Actor.current(), null, b.name().strip(), b.homeScreen(), b.allBranches(), b.permissions()));
    }

    @PutMapping("/roles/{id}")
    @PreAuthorize("hasAuthority('role.manage')")
    ApiResponse<Team.Role> updateRole(@PathVariable UUID id, @Valid @RequestBody RoleInput b) {
        return ApiResponse.ok("Saved", team.saveRole(Actor.current(), id, b.name().strip(), b.homeScreen(), b.allBranches(), b.permissions()));
    }

    @GetMapping("/permissions")
    @PreAuthorize("hasAuthority('member.view')")
    ApiResponse<List<Team.Permission>> permissions() {
        return ApiResponse.ok("OK", team.permissions());
    }
}
