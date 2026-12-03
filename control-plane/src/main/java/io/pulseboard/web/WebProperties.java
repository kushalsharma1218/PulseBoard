package io.pulseboard.web;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings the browser app needs to sign people in.
 *
 * @param oidcAuthority Keycloak realm URL as the browser reaches it
 * @param clientId      Keycloak client the browser app signs in with
 */
@ConfigurationProperties("pulseboard.web")
public record WebProperties(String oidcAuthority, String clientId) {

    public WebProperties {
        oidcAuthority = oidcAuthority == null || oidcAuthority.isBlank()
                ? "http://localhost:8081/realms/pulseboard" : oidcAuthority.replaceAll("/+$", "");
        clientId = clientId == null || clientId.isBlank() ? "pulseboard-web" : clientId;
    }
}
