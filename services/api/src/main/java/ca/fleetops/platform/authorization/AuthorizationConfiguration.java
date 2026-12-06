package ca.fleetops.platform.authorization;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Registers the early permission check for every request (ID-4). */
@Configuration(proxyBeanMethods = false)
public class AuthorizationConfiguration implements WebMvcConfigurer {

    private final AccessInterceptor interceptor;

    public AuthorizationConfiguration(AccessInterceptor interceptor) {
        this.interceptor = interceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(interceptor);
    }
}
