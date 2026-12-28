package com.astral.qt.service;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class QtPluginDnsTest {
    private static final URI CNB = URI.create("https://cnb.cool/download/test?ignored=1");
    private static final InetAddress PUBLIC = InetAddress.ofLiteral("93.184.216.34");
    private static final InetAddress RESERVED = InetAddress.ofLiteral("198.18.0.1");

    private static long deadline() {
        return System.nanoTime() + Duration.ofSeconds(2).toNanos();
    }

    @Test
    void usesSystemAnswerOnceAndKeepsTheOriginalDeadline() throws Exception {
        var calls = new AtomicInteger();
        var resolver = new QtPluginDns(
                uri -> {
                    calls.incrementAndGet();
                    return new InetAddress[] {PUBLIC};
                },
                (host, budget) -> fail());
        assertArrayEquals(new InetAddress[] {PUBLIC}, resolver.resolve(CNB, deadline()));
        assertThrows(IOException.class, () -> resolver.resolve(CNB, System.nanoTime() - 1));
        assertEquals(1, calls.get());
    }

    @Test
    void resolvesOnlyOfficialHostsAndDiscardsEntireMixedAnswer() throws Exception {
        var retries = new AtomicInteger();
        var resolver = new QtPluginDns(
                uri -> {
                    if (uri.getHost().equals("asset.cnb.cool")) throw new UnknownHostException("private-value");
                    return new InetAddress[] {PUBLIC, RESERVED};
                },
                (host, budget) -> {
                    assertTrue(host.equals("cnb.cool") || host.equals("asset.cnb.cool"));
                    assertTrue(budget.isPositive() && budget.toSeconds() < 2);
                    retries.incrementAndGet();
                    return new InetAddress[] {PUBLIC};
                });
        assertArrayEquals(new InetAddress[] {PUBLIC}, resolver.resolve(CNB, deadline()));
        assertArrayEquals(
                new InetAddress[] {PUBLIC}, resolver.resolve(URI.create("https://asset.cnb.cool/object"), deadline()));
        for (String value : new String[] {
            "https://cnb.cool.example.com/", "http://cnb.cool/", "https://cnb.cool:444/", "https://user@cnb.cool/"
        }) {
            assertThrows(IOException.class, () -> resolver.resolve(URI.create(value), deadline()));
        }
        assertEquals(2, retries.get());
    }

    @Test
    void neverPinsForbiddenOrEmptySecondaryResults() {
        for (var invalid : new InetAddress[][] {
            {},
            {RESERVED},
            {PUBLIC, RESERVED},
            {InetAddress.ofLiteral("169.254.169.254")},
            {InetAddress.ofLiteral("::1")}
        }) {
            var resolver = new QtPluginDns(
                    uri -> {
                        throw new UnknownHostException("private-value");
                    },
                    (host, budget) -> invalid);
            var error = assertThrows(IOException.class, () -> resolver.resolve(CNB, deadline()));
            assertTrue(error.getMessage().contains("域名解析失败"));
            assertFalse(error.getMessage().contains("private-value"));
        }
    }

    @Test
    void readsOnlyAnswersBoundToTheCorrectQuestionAndCnameChain() throws Exception {
        var mapper = new ObjectMapper();
        var body = """
                {"Status":0,"Question":{"name":"cnb.cool.","type":1},"Answer":[
                  {"name":"other.example.","type":1,"data":"127.0.0.1"},
                  {"name":"server.example.","type":1,"data":"93.184.216.34"},
                  {"name":"alias.example.","type":5,"data":"server.example."},
                  {"name":"CNB.COOL.","type":5,"data":"alias.example."}]}
                """;
        assertArrayEquals(new InetAddress[] {PUBLIC}, QtPluginDns.parse(mapper.readTree(body), "cnb.cool"));
        assertThrows(IOException.class, () -> QtPluginDns.parse(mapper.readTree(body), "asset.cnb.cool"));
        assertThrows(
                IOException.class,
                () -> QtPluginDns.parse(mapper.readTree(body.replace("93.184.216.34", "other.example")), "cnb.cool"));
    }
}
