package com.urlshortener;

import com.urlshortener.config.UrlShortenerProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * Process entry point.
 *
 * {@code @SpringBootApplication} is three annotations in one:
 * <ul>
 *   <li>{@code @Configuration} — this class can declare beans</li>
 *   <li>{@code @EnableAutoConfiguration} — classpath starters (web, JPA, Redis) wire themselves</li>
 *   <li>{@code @ComponentScan} — picks up {@code @Component}/{@code @Service}/{@code @RestController}
 *       under {@code com.urlshortener}</li>
 * </ul>
 *
 * We enable type-safe config ({@link UrlShortenerProperties}) here so every module can inject it
 * instead of reading {@code @Value} strings from random places.
 */
@SpringBootApplication
@EnableConfigurationProperties(UrlShortenerProperties.class)
public class UrlShortenerApplication {

    public static void main(String[] args) {
        SpringApplication.run(UrlShortenerApplication.class, args);
    }
}
