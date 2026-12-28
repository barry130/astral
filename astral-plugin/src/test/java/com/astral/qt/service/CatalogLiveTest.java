package com.astral.qt.service;

import java.net.URI;
import java.time.Duration;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CatalogLiveTest {
    @Test void verifyRelease() throws Exception {
        var mapper = new ObjectMapper();
        var catalog = new QtPluginCatalog(mapper);
        var tag = "plugins-2026122801";
        var bytes = QtPluginCatalog.fetch(URI.create(QtPluginCatalog.BASE + tag + "/plugins.json"), Duration.ofSeconds(15), QtPluginCatalog::approve);
        System.out.println("LIVE catalog length " + bytes.length);
        var rows = catalog.list(tag);
        assertEquals(8, rows.size());
        for (var row : rows) {
            assertEquals(row, catalog.verified(tag, row.id(), row.sha256()));
            var file = QtPluginCatalog.fetch(URI.create(row.url()), Duration.ofSeconds(15), QtPluginCatalog::approve);
            assertEquals(row, catalog.local(java.util.Base64.getEncoder().encodeToString(file)));
            System.out.println("LIVE verified local and online " + row.id());
        }
    }
}
