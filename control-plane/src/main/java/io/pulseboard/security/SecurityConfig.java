package io.pulseboard.security;

import io.pulseboard.web.WebProperties;
import java.net.URI;
import org.springframework.boot.actuate.autoconfigure.security.servlet.EndpointRequest;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;

@Configuration
@EnableConfigurationProperties(WebProperties.class)
public class SecurityConfig {

    @Bean
    SecurityFilterChain security(HttpSecurity http, WebProperties web) throws Exception {
        http
            .csrf(AbstractHttpConfigurer::disable)   // API uses bearer tokens, never cookies
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a -> a
                .requestMatchers(EndpointRequest.to("health", "prometheus", "info")).permitAll()
                .requestMatchers("/status/**").permitAll()
                // the browser app's files; the data it shows still needs a token
                .requestMatchers(HttpMethod.GET, "/", "/index.html", "/app", "/app/**", "/assets/**",
                        "/favicon.svg", "/config.json").permitAll()
                .anyRequest().authenticated())
            .headers(h -> h
                .contentSecurityPolicy(c -> c.policyDirectives(contentSecurityPolicy(web)))
                .referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.SAME_ORIGIN)))
            .oauth2ResourceServer(o -> o.jwt(Customizer.withDefaults()));
        return http.build();
    }

    /** Only this app's own files run; the only other place the page may talk to is Keycloak, to sign in. */
    static String contentSecurityPolicy(WebProperties web) {
        URI auth = URI.create(web.oidcAuthority());
        String keycloak = auth.getScheme() + "://" + auth.getAuthority();
        return "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; font-src 'self'; "
                + "connect-src 'self' " + keycloak + "; frame-src " + keycloak + "; "
                + "object-src 'none'; base-uri 'self'; form-action 'self' " + keycloak + "; frame-ancestors 'none'";
    }
}
