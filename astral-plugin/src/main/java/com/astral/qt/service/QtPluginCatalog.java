package com.astral.qt.service;

import com.astral.common.http.BoundedHttpTransport;
import com.astral.common.http.NetworkAddresses;
import com.astral.qt.common.QtException;
import com.astral.qt.dto.vo.QtPluginEntry;
import com.astral.qt.entity.QtSourceRelease;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 管理端只能读取官方发行目录，数据库仅接收通过内置发布公钥校验的插件信息。 */
@Component
public class QtPluginCatalog {
    static final String BASE = "https://cnb.cool/canace/qt-sources-sdk/-/releases/download/";
    private static final String HEADER = "/*__QT_PLUGIN__";
    private static final String SIGN = "/*__QT_SIGN__";
    private static final String PUBLIC_KEY = "mOti+JoaX2Tn6VaP91E+TaYrth4oGaUqASv9Ot4NDcE=";
    private static final int LIMIT = 4 * 1024 * 1024;
    private final ObjectMapper mapper;
    private final PublicKey signer;
    private final Download download;

    @FunctionalInterface
    interface Download {
        byte[] read(URI uri) throws IOException;
    }

    @Autowired
    public QtPluginCatalog(ObjectMapper mapper) throws GeneralSecurityException {
        this(mapper, publicKey(), uri -> fetch(uri, Duration.ofSeconds(15), QtPluginCatalog::approve));
    }

    QtPluginCatalog(ObjectMapper mapper, PublicKey signer, Download download) {
        this.mapper = mapper;
        this.signer = signer;
        this.download = download;
    }

    private static PublicKey publicKey() throws GeneralSecurityException {
        byte[] key = HexFormat.of()
                .parseHex("302a300506032b6570032100"
                        + HexFormat.of().formatHex(Base64.getDecoder().decode(PUBLIC_KEY)));
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(key));
    }

    static InetAddress[] approve(URI target) throws IOException {
        if (!"https".equalsIgnoreCase(target.getScheme())
                || target.getHost() == null
                || target.getUserInfo() != null
                || target.getFragment() != null
                || (target.getPort() != -1 && target.getPort() != 443)) {
            throw new IOException("插件地址必须使用 HTTPS");
        }
        InetAddress[] addresses = InetAddress.getAllByName(target.getHost());
        for (InetAddress address : addresses) {
            if (NetworkAddresses.isMetadata(address) || !NetworkAddresses.isPublic(address)) {
                throw new IOException("插件下载地址无效");
            }
        }
        return addresses;
    }

    static byte[] fetch(URI initial, Duration budget, BoundedHttpTransport.TargetPolicy policy) throws IOException {
        URI target = initial;
        long deadline = System.nanoTime() + budget.toNanos();
        for (int hop = 0; hop <= 5; hop++) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw new IOException("插件下载超时");
            BoundedHttpTransport.Response response;
            try {
                response = BoundedHttpTransport.send(
                        target,
                        "GET",
                        Map.of("User-Agent", "Astral-PluginCatalog/2", "Accept-Encoding", "identity"),
                        null,
                        Duration.ofNanos(remaining),
                        LIMIT,
                        policy);
            } catch (IOException failure) {
                String reason = switch (String.valueOf(failure.getMessage())) {
                    case "HTTP 请求超时" -> "请求超时";
                    case "HTTP 地址解析繁忙", "HTTP 目标没有获准的地址", "HTTP 目标地址未获批准或无法解析" -> "域名解析失败或地址不符合网络策略";
                    case "HTTP 响应超过体积上限" -> "响应超过 4 MiB";
                    default -> "连接或读取失败";
                };
                throw new DownloadError(hop, reason);
            }
            int status = response.status();
            if (status == 200) return response.body();
            String location = response.header("location");
            if (!Set.of(301, 302, 303, 307, 308).contains(status) || location.isBlank()) {
                throw new DownloadError(hop, status == 404 ? "文件不存在（HTTP 404）" : "返回 HTTP " + status);
            }
            try {
                target = target.resolve(location);
            } catch (IllegalArgumentException invalid) {
                throw new DownloadError(hop, "重定向地址无效");
            }
        }
        throw new DownloadError(5, "重定向次数过多");
    }

    private static final class DownloadError extends IOException {
        DownloadError(int hop, String reason) {
            super((hop == 0 ? "CNB 发行站" : "CNB 附件站") + reason);
        }
    }

    private byte[] readOfficial(String path) {
        try {
            return download.read(URI.create(path));
        } catch (DownloadError error) {
            throw new QtException(error.getMessage() + "，可改用本地官方插件文件");
        } catch (IOException | IllegalArgumentException error) {
            throw new QtException("服务器无法连接 CNB，可改用本地官方插件文件");
        }
    }

    public List<QtPluginEntry> list(String tag) {
        require(tag != null && tag.matches("plugins-[0-9]{10,12}"), "请填写完整的插件发行标签");
        byte[] bytes = readOfficial(BASE + tag + "/plugins.json");
        try {
            return parse(mapper.readTree(bytes), tag);
        } catch (QtException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new QtException("CNB 返回的目录不是有效的插件 JSON 文件");
        }
    }

    List<QtPluginEntry> parse(JsonNode root, String tag) {
        if (root == null) throw new QtException("官方目录为空");
        require(
                number(root, "schema") == 4
                        && number(root, "hostApiVersion") == 2
                        && tag.equals(root.path("tag").asString("")),
                "官方目录标签或协议不符");
        JsonNode plugins = root.path("plugins");
        require(plugins.isArray() && plugins.size() > 0 && plugins.size() <= 64, "插件数量无效");
        List<QtPluginEntry> entries = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (JsonNode item : plugins) {
            QtPluginEntry entry = entry(item);
            require(ids.add(entry.id()), "插件重复");
            entries.add(entry);
        }
        return List.copyOf(entries);
    }

    private QtPluginEntry entry(JsonNode item) {
        String id = string(item, "id", 80);
        String platform = string(item, "platform", 32);
        require(
                platform.matches("[a-z][a-z0-9_-]{0,31}")
                        && ("quietmusic." + platform).equals(id)
                        && !Set.of("local", "podcast", "broadcast", "all", "aggregate", "download", "file")
                                .contains(platform),
                "非法音乐平台");
        long code = number(item, "versionCode");
        long size = number(item, "size");
        String hash = string(item, "sha256", 64);
        String url = BASE + "plugins-" + code + "/" + id + ".qtplugin";
        require(
                code >= 1000000000L
                        && code <= 999999999999L
                        && number(item, "apiVersion") == 2
                        && "script".equals(string(item, "format", 12)),
                "插件版本或格式不兼容");
        require(
                size > 0 && size <= LIMIT && hash.matches("[a-f0-9]{64}") && url.equals(string(item, "url", 512)),
                "插件大小、摘要或地址不合法");
        List<Long> systems = new ArrayList<>();
        require(item.path("systems").isArray(), "缺少支持系统");
        for (JsonNode system : item.path("systems")) {
            long value = system.asLong(0);
            require(
                    system.isIntegralNumber() && QtSourceRelease.isSupportedPlatform(value) && !systems.contains(value),
                    "插件系统不合法");
            systems.add(value);
        }
        List<String> permissions = strings(item.path("permissions"), 2, 16);
        require(
                !systems.isEmpty()
                        && permissions.contains("network")
                        && Set.of("network", "account").containsAll(permissions)
                        && new HashSet<>(permissions).size() == permissions.size(),
                "系统或权限声明不合法");
        return new QtPluginEntry(
                id,
                string(item, "name", 120),
                platform,
                "script",
                2,
                code,
                string(item, "versionName", 64),
                systems,
                permissions,
                url,
                hash,
                size,
                item.has("notes") ? strings(item.path("notes"), 32, 1024) : List.of(),
                List.of());
    }

    public QtPluginEntry verified(String tag, String id, String hash) {
        QtPluginEntry row = list(tag).stream()
                .filter(entry -> entry.id().equals(id) && entry.sha256().equals(hash))
                .findFirst()
                .orElseThrow(() -> new QtException("插件已变化，请重新预览目录"));
        QtPluginEntry signed = verifyFile(readOfficial(row.url()));
        require(signed.equals(row), "目录与签名清单不符");
        return signed;
    }

    public QtPluginEntry local(String content) {
        require(content != null && !content.isBlank() && content.length() <= 5592408, "请选择不超过 4 MiB 的官方插件");
        try {
            return verifyFile(Base64.getDecoder().decode(content));
        } catch (IllegalArgumentException invalid) {
            throw new QtException("插件文件编码无效");
        }
    }

    private QtPluginEntry verifyFile(byte[] bytes) {
        require(bytes.length > 0 && bytes.length <= LIMIT, "插件大小无效");
        try {
            String digest = HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            String text = StandardCharsets.UTF_8
                    .newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(bytes))
                    .toString();
            int line = text.indexOf('\n');
            int pos = text.lastIndexOf(SIGN);
            require(
                    text.startsWith(HEADER)
                            && line > HEADER.length() + 2
                            && line <= 65536
                            && text.startsWith("*/", line - 2)
                            && pos > line
                            && text.stripTrailing().endsWith("*/"),
                    "插件文件不完整");
            String tail = text.stripTrailing();
            JsonNode block = mapper.readTree(tail.substring(pos + SIGN.length(), tail.length() - 2));
            require("ed25519".equals(string(block, "alg", 16)), "插件签名算法不兼容");
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(signer);
            verifier.update(text.substring(0, pos).getBytes(StandardCharsets.UTF_8));
            require(verifier.verify(Base64.getDecoder().decode(string(block, "sig", 128))), "官方签名无效");
            var header = mapper.readTree(text.substring(HEADER.length(), line - 2));
            require(header.isObject() && !header.has("url") && !header.has("size") && !header.has("sha256"), "插件头不合法");
            var manifest = (tools.jackson.databind.node.ObjectNode) header;
            String file = string(header, "id", 80) + ".qtplugin";
            manifest.put("url", BASE + "plugins-" + number(header, "versionCode") + "/" + file);
            manifest.put("size", bytes.length);
            manifest.put("sha256", digest);
            return entry(manifest);
        } catch (QtException e) {
            throw e;
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            throw new QtException("无法验证官方插件，请检查文件格式和签名");
        }
    }

    private static long number(JsonNode item, String key) {
        JsonNode value = item.path(key);
        require(value.isIntegralNumber() && value.canConvertToLong(), "目录数字字段无效");
        return value.asLong();
    }

    private static String string(JsonNode item, String key, int limit) {
        JsonNode value = item.path(key);
        require(
                value.isString()
                        && !value.asString().isBlank()
                        && value.asString().length() <= limit,
                "目录文本字段无效");
        return value.asString();
    }

    private static List<String> strings(JsonNode array, int max, int length) {
        require(array.isArray() && array.size() <= max, "目录列表无效");
        List<String> values = new ArrayList<>();
        for (JsonNode value : array) {
            require(value.isString() && value.asString().length() <= length, "目录列表内容无效");
            values.add(value.asString());
        }
        return List.copyOf(values);
    }

    private static void require(boolean valid, String message) {
        if (!valid) throw new QtException(message);
    }
}
