package io.github.vineetsaharan.api.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Serves the built dashboard from a folder when one is configured, so the API and the UI run as one process. */
@Configuration
class DashboardConfig implements WebMvcConfigurer {

    private final ApiProperties properties;

    DashboardConfig(ApiProperties properties) {
        this.properties = properties;
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        if (properties.dashboardPath() != null) {
            registry.addViewController("/").setViewName("forward:/index.html");
        }
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        if (properties.dashboardPath() != null) {
            String location = properties.dashboardPath().toUri().toString();
            registry.addResourceHandler("/**").addResourceLocations(location.endsWith("/") ? location : location + "/");
        }
    }
}
