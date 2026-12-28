package com.astral.qt.service;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class QtPluginCatalogHttpTest {
    @Test
    void realTransportRechecksRedirectsLimitsHopsSizeAndTotalTime() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var checks = new AtomicInteger();
        server.createContext("/next", exchange -> {
            exchange.getResponseHeaders().add("Location", "/good");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/good", exchange -> {
            exchange.sendResponseHeaders(200, 2);
            exchange.getResponseBody().write(new byte[] {1, 2});
            exchange.close();
        });
        server.createContext("/loop", exchange -> {
            exchange.getResponseHeaders().add("Location", "/loop");
            exchange.sendResponseHeaders(307, -1);
            exchange.close();
        });
        server.createContext("/large", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 0);
                byte[] chunk = new byte[65536];
                for (int i = 0; i < 65; i++) exchange.getResponseBody().write(chunk);
            }
        });
        server.createContext("/slow", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 64);
                for (int i = 0; i < 64; i++) {
                    exchange.getResponseBody().write(i);
                    exchange.getResponseBody().flush();
                    Thread.sleep(50);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try {
            URI root = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            QtPluginCatalog.Resolver policy = (uri, deadline) -> {
                checks.incrementAndGet();
                return InetAddress.getAllByName(uri.getHost());
            };
            var budget = Duration.ofSeconds(2);
            assertArrayEquals(new byte[] {1, 2}, QtPluginCatalog.fetch(root.resolve("/next"), budget, policy));
            assertEquals(2, checks.get());
            checks.set(0);
            assertThrows(IOException.class, () -> QtPluginCatalog.fetch(root.resolve("/loop"), budget, policy));
            assertEquals(6, checks.get());
            assertThrows(IOException.class, () -> QtPluginCatalog.fetch(root.resolve("/large"), budget, policy));
            assertTimeoutPreemptively(
                    budget,
                    () -> assertThrows(
                            IOException.class,
                            () -> QtPluginCatalog.fetch(root.resolve("/slow"), Duration.ofMillis(200), policy)));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void distinguishesUnresolvedDomainFromNetworkPolicyWithoutLeakingTheAddress() {
        URI target = URI.create("https://example.org/");
        var missing = new QtPluginDns(
                uri -> {
                    throw new java.net.UnknownHostException("private-value");
                },
                (host, budget) -> fail());
        var unknown = assertThrows(
                IOException.class, () -> QtPluginCatalog.fetch(target, Duration.ofSeconds(1), missing::resolve));
        assertTrue(unknown.getMessage().contains("域名解析失败"));
        assertFalse(unknown.getMessage().contains("private-value"));
        var restricted = new QtPluginDns(
                uri -> {
                    throw new IOException("private-value");
                },
                (host, budget) -> fail());
        var denied = assertThrows(
                IOException.class, () -> QtPluginCatalog.fetch(target, Duration.ofSeconds(1), restricted::resolve));
        assertTrue(denied.getMessage().contains("未通过公网校验"));
        assertFalse(denied.getMessage().contains("private-value"));
    }

    @Test
    void productionPolicyOnlyAcceptsHttpsWithPublicAddresses() {
        for (String address : new String[] {
            "http://example.org/",
            "https://127.0.0.1/",
            "https://[::1]/",
            "https://user@example.org/",
            "https://example.org:8000/"
        }) {
            var resolver = new QtPluginDns(uri -> InetAddress.getAllByName(uri.getHost()), (host, budget) -> fail());
            assertThrows(
                    IOException.class, () -> resolver.resolve(URI.create(address), System.nanoTime() + 1_000_000_000L));
        }
    }
}
