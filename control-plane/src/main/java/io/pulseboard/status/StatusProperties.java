package io.pulseboard.status;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param cacheSeconds           how long a built public view is reused (the endpoints are unauthenticated)
 * @param maxSubscribersPerPage  SSE connections per page on this instance; extra ones get 503
 * @param heartbeatMillis        interval of the SSE keep-alive comment
 */
@ConfigurationProperties("pulseboard.status")
public record StatusProperties(@DefaultValue("5") int cacheSeconds,
                               @DefaultValue("500") int maxSubscribersPerPage,
                               @DefaultValue("15000") long heartbeatMillis) {}
