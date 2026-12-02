package io.pulseboard.search;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param refreshOnWrite  wait until an index write is searchable (slower writes; for tests / read-your-writes)
 * @param reindexOnStartup rebuild the index from Postgres at startup to repair drift
 */
@ConfigurationProperties("pulseboard.search")
public record SearchProperties(@DefaultValue("false") boolean refreshOnWrite,
                               @DefaultValue("true") boolean reindexOnStartup) {}
