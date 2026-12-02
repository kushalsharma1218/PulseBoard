package io.pulseboard.status;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Live-viewer (SSE) limits apply per control-plane instance; extra connections get 503.
 *
 * @param cacheSeconds           how long a built public view is reused (the endpoints are unauthenticated)
 * @param maxSubscribersPerPage  connections per page
 * @param maxSubscribersPerOwner connections across all pages of one owner, so one owner's pages cannot use up
 *                               the instance-wide budget and lock everyone else out
 * @param maxSubscribersTotal    connections across all pages
 * @param maxPagesPerOwner       status pages one owner may create
 * @param maxStreamMinutes       a stream is closed after this long; browsers' EventSource reconnects by itself,
 *                               so this bounds how long one connection can hold a slot
 * @param heartbeatMillis        interval of the SSE keep-alive comment
 */
@ConfigurationProperties("pulseboard.status")
public record StatusProperties(@DefaultValue("5") int cacheSeconds,
                               @DefaultValue("500") int maxSubscribersPerPage,
                               @DefaultValue("1000") int maxSubscribersPerOwner,
                               @DefaultValue("5000") int maxSubscribersTotal,
                               @DefaultValue("20") int maxPagesPerOwner,
                               @DefaultValue("10") int maxStreamMinutes,
                               @DefaultValue("15000") long heartbeatMillis) {}
