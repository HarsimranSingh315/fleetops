package ca.fleetops.platform.authorization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;

/** ID-4: deny by default at startup. An endpoint without a valid access rule stops the API from starting. */
class AccessInventoryTest {

    /** Synthetic endpoints in the ca.fleetops package, like real controllers. */
    static class Endpoints {
        @Access(AccessLevel.ACCOUNT)
        public void labelled() {
        }

        public void unlabelled() {
        }

        @Access(AccessLevel.PERMISSION)
        public void permissionMissing() {
        }

        @Access(value = AccessLevel.ACCOUNT, permission = Permission.MEMBERS_MANAGE)
        public void permissionNotExpected() {
        }

        @Access(value = AccessLevel.PERMISSION, permission = Permission.MEMBERS_MANAGE)
        public void managed() {
        }
    }

    @Test
    void SEC07_anEndpointWithoutAnAccessRuleStopsTheApiFromStarting() throws Exception {
        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> AccessInventory.verify(map("unlabelled")));
        assertThat(refused.getMessage()).contains("Endpoints.unlabelled has no @Access");
    }

    @Test
    void SEC07_aPermissionRuleMustNameExactlyOnePermission() throws Exception {
        assertThrows(IllegalStateException.class, () -> AccessInventory.verify(map("permissionMissing")));
        assertThrows(IllegalStateException.class, () -> AccessInventory.verify(map("permissionNotExpected")));
    }

    @Test
    void SEC07_labelledEndpointsAreListedWithTheirRule() throws Exception {
        List<AccessInventory.Endpoint> endpoints = AccessInventory.verify(map("labelled", "managed"));
        assertThat(endpoints).extracting(AccessInventory.Endpoint::key)
                .containsExactly("GET /synthetic/labelled", "GET /synthetic/managed");
        assertThat(endpoints.get(1).permission()).isEqualTo(Permission.MEMBERS_MANAGE);
        assertThat(endpoints.get(0).permission()).isNull();
    }

    private static Map<RequestMappingInfo, HandlerMethod> map(String... methods) throws NoSuchMethodException {
        Map<RequestMappingInfo, HandlerMethod> handlers = new LinkedHashMap<>();
        Endpoints bean = new Endpoints();
        for (String method : methods) {
            handlers.put(RequestMappingInfo.paths("/synthetic/" + method).methods(RequestMethod.GET).build(),
                    new HandlerMethod(bean, Endpoints.class.getMethod(method)));
        }
        return handlers;
    }
}
