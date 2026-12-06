package ca.fleetops.platform.authorization;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.http.server.PathContainer;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Every FleetOps endpoint and who may call it (ID-4). At startup the API refuses to run if any endpoint
 * has no {@link Access} (deny by default, enforced before the first request). The generated SEC-07 and
 * SEC-06 tests use this list to find every endpoint; their expected answers are written separately.
 */
@Component
public class AccessInventory implements SmartInitializingSingleton {

    public record Endpoint(String method, String path, AccessLevel level, Permission permission, String handler) {

        public String key() {
            return method + " " + path;
        }
    }

    static final String OWN_PACKAGE = "ca.fleetops.";

    private final RequestMappingHandlerMapping mappings;
    private volatile List<Endpoint> endpoints = List.of();

    public AccessInventory(@Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mappings) {
        this.mappings = mappings;
    }

    @Override
    public void afterSingletonsInstantiated() {
        endpoints = verify(mappings.getHandlerMethods());
    }

    public List<Endpoint> endpoints() {
        return endpoints;
    }

    /**
     * The endpoint pattern (for example {@code /api/v1/memberships/{id}/roles}) that a method and path
     * match, most specific first; used to audit a request without its full address (FND-16).
     */
    public Optional<String> patternFor(String method, String path) {
        PathContainer container = PathContainer.parsePath(path == null ? "" : path);
        return endpoints.stream()
                .filter(e -> e.method().equals(method))
                .map(e -> PathPatternParser.defaultInstance.parse(e.path()))
                .filter(pattern -> pattern.matches(container))
                .sorted(PathPattern.SPECIFICITY_COMPARATOR)
                .map(PathPattern::getPatternString)
                .findFirst();
    }

    /** Lists FleetOps endpoints; throws if any lacks a valid {@link Access}. Framework endpoints are skipped. */
    static List<Endpoint> verify(Map<RequestMappingInfo, HandlerMethod> handlers) {
        List<Endpoint> found = new ArrayList<>();
        TreeSet<String> problems = new TreeSet<>();
        handlers.forEach((info, handler) -> {
            if (!handler.getBeanType().getName().startsWith(OWN_PACKAGE)) {
                return;
            }
            String name = handler.getBeanType().getSimpleName() + "." + handler.getMethod().getName();
            Access access = handler.getMethodAnnotation(Access.class);
            if (access == null) {
                problems.add(name + " has no @Access");
                return;
            }
            boolean needsPermission = access.value() == AccessLevel.PERMISSION;
            if (needsPermission != (access.permission().length == 1) || access.permission().length > 1) {
                problems.add(name + ": PERMISSION needs exactly one permission, other levels none");
                return;
            }
            Permission permission = needsPermission ? access.permission()[0] : null;
            if (info.getMethodsCondition().getMethods().isEmpty()) {
                problems.add(name + " accepts every HTTP method; declare one");
                return;
            }
            for (var method : info.getMethodsCondition().getMethods()) {
                for (String path : info.getPatternValues()) {
                    found.add(new Endpoint(method.name(), path, access.value(), permission, name));
                }
            }
        });
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Endpoints without a valid access rule (ID-4, deny by default): " + problems);
        }
        found.sort(Comparator.comparing(Endpoint::key));
        return List.copyOf(found);
    }
}
