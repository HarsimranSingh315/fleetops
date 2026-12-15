package ca.fleetops.platform.authorization;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** G-8 (#94): the permissions /me shows come from the same matrix the API checks every request against. */
class EffectivePermissionsTest {

    @Test
    void SEC07_effectivePermissionsAreExactlyWhatTheMatrixGrants() {
        for (Map.Entry<String, Set<Permission>> role : RolePermissions.matrix().entrySet()) {
            List<String> expected = role.getValue().stream().map(Permission::key).sorted().toList();
            assertThat(RolePermissions.effective(List.of(role.getKey()), "active")).as(role.getKey()).isEqualTo(expected);
        }
        // Several roles: the union, each key once.
        List<String> both = RolePermissions.effective(List.of("dispatcher", "accounting"), "active");
        assertThat(both).doesNotHaveDuplicates().contains("loads.dispatch", "charges.approve").isSorted();
        // Unknown or wrongly cased roles grant nothing.
        assertThat(RolePermissions.effective(List.of("superuser", "OWNER"), "active")).isEmpty();
    }

    @Test
    void SEC07_onlyReadingPermissionsStayEffectiveInASuspendedOrganization() {
        for (Map.Entry<String, Set<Permission>> role : RolePermissions.matrix().entrySet()) {
            List<String> active = RolePermissions.effective(List.of(role.getKey()), "active");
            List<String> suspended = RolePermissions.effective(List.of(role.getKey()), "suspended");
            List<String> reads = RolePermissions.READS.stream().map(Permission::key).toList();
            assertThat(suspended).as(role.getKey()).isSubsetOf(active).isSubsetOf(reads)
                    .containsExactlyElementsOf(active.stream().filter(reads::contains).toList());
        }
        // Writes, including leaving the organization, are refused while it is suspended (PLT-05).
        assertThat(RolePermissions.effective(List.of("owner"), "suspended")).doesNotContain("membership.leave", "work.assign",
                "charges.propose").contains("loads.view", "billing.read");
    }
}
