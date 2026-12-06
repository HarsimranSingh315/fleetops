package ca.fleetops.platform.membership.api;

import ca.fleetops.platform.authorization.Access;
import ca.fleetops.platform.authorization.AccessLevel;
import ca.fleetops.platform.authorization.Permission;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import ca.fleetops.platform.membership.application.MemberService;
import ca.fleetops.platform.membership.application.MemberService.MemberView;

/** Members of the selected organization (ID-3a, PLT-04). The rules are in {@link MemberService}. */
@RestController
@RequestMapping("/api/v1/memberships")
public class MemberController {

    public record RolesRequest(List<String> roles) {
    }

    public record RolesView(List<String> roles) {
    }

    private final MemberService members;

    public MemberController(MemberService members) {
        this.members = members;
    }

    @GetMapping
    @Access(value = AccessLevel.PERMISSION, permission = Permission.MEMBERS_MANAGE)
    public List<MemberView> list() {
        return members.list();
    }

    @PatchMapping("/{id}/roles")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.MEMBERS_MANAGE)
    public RolesView changeRoles(@PathVariable("id") UUID id, @RequestBody RolesRequest request) {
        return new RolesView(members.changeRoles(id, request.roles()));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    // Leaving (your own membership) needs membership.leave; removing someone else needs members.manage.
    // Which one applies depends on the target, so MemberService decides inside its transaction.
    @Access(AccessLevel.ACCOUNT)
    public void remove(@PathVariable("id") UUID id) {
        members.remove(id);
    }
}
