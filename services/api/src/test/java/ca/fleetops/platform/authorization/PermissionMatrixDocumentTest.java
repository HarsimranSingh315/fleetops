package ca.fleetops.platform.authorization;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

/**
 * ID-4: {@code docs/engineering/permission-matrix.md} (the canonical, founder-approved table) and
 * {@link RolePermissions} must agree, both ways. Changing one without the other fails the build.
 */
class PermissionMatrixDocumentTest {

    @Test
    void SEC07_theDocumentedRoleTableAndTheCodeAgree() throws Exception {
        List<String> lines = Files.readAllLines(Path.of("../../docs/engineering/permission-matrix.md"));
        List<String> roles = null;
        Map<String, Set<Permission>> documented = new TreeMap<>();
        for (String line : lines) {
            if (line.startsWith("| Permission |")) {
                roles = new ArrayList<>();
                for (String cell : cells(line).subList(1, cells(line).size())) {
                    roles.add(cell);
                    documented.put(cell, EnumSet.noneOf(Permission.class));
                }
            } else if (roles != null && line.startsWith("| `")) {
                List<String> cells = cells(line);
                Permission permission = byKey(cells.get(0).replace("`", ""));
                for (int i = 0; i < roles.size(); i++) {
                    if ("✓".equals(cells.get(i + 1))) {
                        documented.get(roles.get(i)).add(permission);
                    }
                }
            } else if (roles != null && !line.startsWith("|")) {
                break;
            }
        }
        assertThat(documented).as("roles × permissions in permission-matrix.md").isEqualTo(new TreeMap<>(RolePermissions.matrix()));
    }

    @Test
    void SEC07_unknownRolesGetNothing() {
        for (Permission permission : Permission.values()) {
            assertThat(RolePermissions.allows(List.of("superuser", "OWNER", ""), permission)).isFalse();
        }
    }

    private static List<String> cells(String line) {
        List<String> cells = new ArrayList<>();
        for (String cell : line.substring(1, line.lastIndexOf('|')).split("\\|", -1)) {
            cells.add(cell.trim());
        }
        return cells;
    }

    private static Permission byKey(String key) {
        for (Permission permission : Permission.values()) {
            if (permission.key().equals(key)) {
                return permission;
            }
        }
        throw new AssertionError("permission-matrix.md names an unknown permission: " + key);
    }
}
