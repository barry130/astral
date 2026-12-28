package com.astral.qt.service;

import com.astral.common.http.BoundedHttpTransport;
import com.astral.common.http.NetworkAddresses;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Resolve only the two CNB release hosts over HTTPS if the container's resolver fails. */
@Slf4j
final class QtPluginDns {
    private static final Set<String> CNB = Set.of("cnb.cool", "asset.cnb.cool");
    private final BoundedHttpTransport.TargetPolicy primary;
    private final Backup backup;

    @FunctionalInterface
    interface Backup {
        InetAddress[] lookup(String host, Duration budget) throws IOException;
    }

    static final class ResolutionFailure extends IOException {
        ResolutionFailure(String reason) {
            super(reason);
        }
    }

    QtPluginDns(ObjectMapper mapper) {
        this(uri -> InetAddress.getAllByName(uri.getHost()), (host, budget) -> query(mapper, host, budget));
    }

    QtPluginDns(BoundedHttpTransport.TargetPolicy primary, Backup backup) {
        this.primary = primary;
        this.backup = backup;
    }

    InetAddress[] resolve(URI target, long deadline) throws IOException {
        if (!"https".equalsIgnoreCase(target.getScheme())
                || target.getHost() == null
                || target.getUserInfo() != null
                || target.getFragment() != null
                || (target.getPort() != -1 && target.getPort() != 443)) {
            throw new ResolutionFailure("下载地址必须使用 HTTPS 标准端口");
        }
        String host = target.getHost().toLowerCase(Locale.ROOT);
        boolean official = CNB.contains(host);
        String reason;
        var primaryBudget = budget(deadline, official ? 2200 : 5000);
        try {
            var addresses = BoundedHttpTransport.approve(target, primaryBudget, uri -> {
                var answers = primary.approve(uri);
                if (publicOnly(answers)) return answers;
                if (official)
                    log.warn("QT_CNBDNS host={} rejected={} count={}", host, category(answers), answers.length);
                return new InetAddress[0];
            });
            if (addresses.length > 0) return addresses;
            reason = "系统 DNS 返回空结果或非公网地址";
        } catch (IOException failure) {
            reason = switch (String.valueOf(failure.getMessage())) {
                case "HTTP 域名解析失败" -> "系统 DNS 域名解析失败";
                case "HTTP 请求超时" -> "系统 DNS 解析超时";
                case "HTTP 地址解析繁忙" -> throw new ResolutionFailure("域名解析繁忙，请稍后重试");
                default -> throw new ResolutionFailure("地址未通过公网校验");
            };
        }
        if (!official) throw new ResolutionFailure(reason);

        // Discard the entire first answer. Never pass private, mixed or fake-IP results to the transport.
        log.warn("QT_CNBDNS host={} cause={} retry=DoH", host, reason);
        try {
            var addresses = backup.lookup(host, budget(deadline, 3300));
            if (!publicOnly(addresses)) throw new ResolutionFailure("安全 DNS 未返回有效公网地址");
            log.info("QT_CNBDNS host={} resolved=DoH count={}", host, addresses.length);
            return addresses;
        } catch (ResolutionFailure failure) {
            throw new ResolutionFailure(reason + "，" + failure.getMessage());
        } catch (IOException failure) {
            throw new ResolutionFailure(reason + "，备用 DNS 连接失败，请检查后端容器的 HTTPS 出站网络");
        }
    }

    private static Duration budget(long deadline, long maxMillis) throws ResolutionFailure {
        long left = deadline - System.nanoTime();
        if (left <= 0) throw new ResolutionFailure("请求超时");
        return Duration.ofNanos(Math.min(left, Duration.ofMillis(maxMillis).toNanos()));
    }

    private static boolean publicOnly(InetAddress[] addresses) {
        for (InetAddress address : addresses) {
            if (!NetworkAddresses.isPublic(address) || NetworkAddresses.isMetadata(address)) return false;
        }
        return addresses.length > 0;
    }

    private static String category(InetAddress[] addresses) {
        for (InetAddress address : addresses) {
            if (address == null) return "empty";
            byte[] ip = address.getAddress();
            if (NetworkAddresses.isMetadata(address)) return "metadata";
            if (ip.length == 4 && (ip[0] & 255) == 198 && (ip[1] == 18 || ip[1] == 19)) return "benchmark-or-fake-ip";
            if (address.isSiteLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress())
                return "private";
        }
        return addresses.length == 0 ? "empty" : "reserved";
    }

    private static InetAddress[] query(ObjectMapper mapper, String host, Duration budget) throws IOException {
        // Only the allowlisted host name is sent. TLS verifies the resolver and CNB independently.
        var endpoint = URI.create("https://dns.alidns.com/resolve?type=A&name=" + host);
        var response = BoundedHttpTransport.send(
                endpoint, "GET", Map.of("Accept", "application/dns-json"), null, budget, 32768, uri ->
                        new InetAddress[] {InetAddress.ofLiteral("223.5.5.5"), InetAddress.ofLiteral("223.6.6.6")});
        if (response.status() != 200) throw new ResolutionFailure("备用 DNS 返回 HTTP " + response.status());
        try {
            return parse(mapper.readTree(response.body()), host);
        } catch (RuntimeException invalid) {
            throw new ResolutionFailure("备用 DNS 响应格式不正确");
        }
    }

    static InetAddress[] parse(JsonNode root, String host) throws ResolutionFailure {
        JsonNode question = root.path("Question");
        if (question.isArray() && question.size() == 1) question = question.get(0);
        JsonNode answers = root.path("Answer");
        if (root.path("Status").asInt(-1) != 0
                || root.path("TC").asBoolean(false)
                || question.path("type").asInt(-1) != 1
                || !host.equals(dnsName(question, "name"))
                || !answers.isArray()
                || answers.size() > 64) throw new ResolutionFailure("备用 DNS 无有效记录");
        Set<String> names = new LinkedHashSet<>();
        names.add(host);
        for (int hop = 0; hop < 8; hop++) {
            int count = names.size();
            for (var record : answers) {
                if (record.path("type").asInt(-1) == 5 && names.contains(dnsName(record, "name"))) {
                    String alias = dnsName(record, "data");
                    if (!alias.isEmpty()) names.add(alias);
                }
            }
            if (count == names.size()) break;
        }
        Set<InetAddress> addresses = new LinkedHashSet<>();
        for (var record : answers) {
            if (record.path("type").asInt(-1) == 1 && names.contains(dnsName(record, "name"))) {
                try {
                    addresses.add(Inet4Address.ofLiteral(record.path("data").asString("")));
                } catch (IllegalArgumentException invalid) {
                    throw new ResolutionFailure("备用 DNS 地址格式不正确");
                }
            }
        }
        return addresses.toArray(InetAddress[]::new);
    }

    private static String dnsName(JsonNode record, String field) {
        String name = record.path(field).asString("").toLowerCase(Locale.ROOT);
        return name.endsWith(".") ? name.substring(0, name.length() - 1) : name;
    }
}
