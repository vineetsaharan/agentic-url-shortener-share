package io.github.vineetsaharan.shortener;

import io.github.vineetsaharan.shortener.common.ShortenerProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

import java.util.TimeZone;

@SpringBootApplication
@EnableConfigurationProperties(ShortenerProperties.class)
public class ShortenerApplication {

    public static void main(String[] args) {
        // Analytics buckets clicks by UTC day and the database session follows the JVM zone, so pin it.
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(ShortenerApplication.class, args);
    }
}
