package com.astral.qt.service;
import java.nio.file.*;
import java.net.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

public class CnbCatalogProbeTest {
    @Test void writeClassPath() throws Exception {
        Files.writeString(Path.of(System.getenv("GITHUB_WORKSPACE"), "ci-runtime-cp"), System.getProperty("java.class.path"));
    }
    public static void main(String[] args) throws Exception {
        var tag = "plugins-2026122801";
        for (var host : new String[]{"cnb.cool", "asset.cnb.cool"}) {
            try {
                var addresses = InetAddress.getAllByName(host);
                var publicOnly = java.util.Arrays.stream(addresses).allMatch(com.astral.common.http.NetworkAddresses::isPublic);
                System.out.println("DNS " + host + " answers=" + addresses.length + " all-public=" + publicOnly);
            } catch (UnknownHostException e) { System.out.println("DNS " + host + " unknown-host"); }
        }
        var catalog = new QtPluginCatalog(new ObjectMapper());
        try {
            var entries = catalog.list(tag);
            if (entries.size()!=8) throw new AssertionError();
            int count = 0;
            for(var row: entries) {
                if(!row.equals(catalog.verified(tag, row.id(), row.sha256()))) throw new AssertionError(row.id());
                count++;
                if(!args[0].equals("all")) break;
            }
            System.out.println("CNB " + args[0]+" direct catalog=8 verified="+count);
            if (args[0].startsWith("baseline")) throw new AssertionError();
        } catch (com.astral.qt.common.QtException error) {
            System.out.println("CNB " + args[0] + " error: " + error.getMessage());
            if (!args[0].startsWith("baseline") || !error.getMessage().contains("域名解析失败或地址不符合网络策略")) throw error;
        }
    }
}
