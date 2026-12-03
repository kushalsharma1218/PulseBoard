package io.pulseboard.web;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import io.pulseboard.AbstractIT;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** The browser app is served from the control-plane without a login; its data still needs one. */
class WebAppIT extends AbstractIT {

    @Test
    void appRoutesLoadTheAppWithoutSigningIn() throws Exception {
        for (String path : new String[] {"/", "/app", "/app/monitors/123", "/app/alerts"}) {
            mvc.perform(get(path).accept(MediaType.TEXT_HTML))
                    .andExpect(status().isOk())
                    .andExpect(forwardedUrl("/index.html"));
        }
    }

    @Test
    void theAppFilesAreInTheJar() throws Exception {
        mvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<div id=\"root\"></div>")));
    }

    @Test
    void aBrowserOpeningAStatusLinkGetsThePageWhileScriptsStillGetJson() throws Exception {
        mvc.perform(get("/status/acme-status").accept(MediaType.TEXT_HTML, MediaType.ALL))
                .andExpect(forwardedUrl("/index.html"));
        mvc.perform(get("/status/does-not-exist").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
    }

    @Test
    void configTellsTheAppHowToSignInAndWhichRegionsExist() throws Exception {
        mvc.perform(get("/config.json"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.oidcAuthority").value("http://localhost:8081/realms/pulseboard"))
                .andExpect(jsonPath("$.clientId").value("pulseboard-web"))
                .andExpect(jsonPath("$.regions", hasItem("us-east")));
    }

    @Test
    void pagesOnlyRunTheirOwnScriptsAndOnlyTalkToKeycloak() throws Exception {
        mvc.perform(get("/app"))
                .andExpect(header().string("Content-Security-Policy", containsString("script-src 'self'")))
                .andExpect(header().string("Content-Security-Policy",
                        containsString("connect-src 'self' http://localhost:8081")))
                .andExpect(header().string("Content-Security-Policy", containsString("frame-ancestors 'none'")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));
    }

    @Test
    void dataStillNeedsALogin() throws Exception {
        mvc.perform(get("/api/monitors")).andExpect(status().isUnauthorized());
        mvc.perform(post("/graphql").contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"{monitors{id}}\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void validationErrorsSayWhichFieldIsWrong() throws Exception {
        mvc.perform(post("/api/monitors").with(user("web-user")).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Internal", "url", "http://169.254.169.254/"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.url").value("must be a public http(s) URL without credentials"))
                .andExpect(jsonPath("$.error", containsString("url")));
    }
}
