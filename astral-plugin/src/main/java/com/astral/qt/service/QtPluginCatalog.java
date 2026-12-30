package com.astral.qt.service;

import com.astral.auth.security.RsaKeyManager;
import com.astral.common.http.BoundedHttpTransport;
import com.astral.qt.common.QtException;
import com.astral.qt.dto.vo.QtPluginEntry;
import com.astral.qt.dto.vo.QtPluginGrantVo;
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
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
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
    private static final String ENCRYPTED = "QTENC1";
    private static final String RECEIPT_DOMAIN = "QuietMusic/official/receipt/v1\n";
    private static final String PUBLIC_KEY = "mOti+JoaX2Tn6VaP91E+TaYrth4oGaUqASv9Ot4NDcE=";
    private static final int LIMIT = 4 * 1024 * 1024;
    private final ObjectMapper mapper;
    private final PublicKey signer;
    private final Download download;
    private final RsaKeyManager keys;

    @FunctionalInterface
    interface Download {
        byte[] read(URI uri) throws IOException;
    }

    @Autowired
    public QtPluginCatalog(ObjectMapper mapper, RsaKeyManager keys) throws GeneralSecurityException {
        this(mapper, publicKey(), uri -> fetch(uri, Duration.ofSeconds(15), new QtPluginDns(mapper)::resolve), keys);
    }

    QtPluginCatalog(ObjectMapper mapper, PublicKey signer, Download download) {
        this(mapper, signer, download, null);
    }

    QtPluginCatalog(ObjectMapper mapper, PublicKey signer, Download download, RsaKeyManager keys) {
        this.keys = keys;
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

    @FunctionalInterface
    interface Resolver {
        InetAddress[] resolve(URI target, long deadline) throws IOException;
    }

    static byte[] fetch(URI initial, Duration budget, Resolver resolver) throws IOException {
        URI target = initial;
        long deadline = System.nanoTime() + budget.toNanos();
        for (int hop = 0; hop <= 5; hop++) {
            BoundedHttpTransport.Response response;
            try {
                InetAddress[] approved = resolver.resolve(target, deadline);
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new IOException("HTTP 请求超时");
                response = BoundedHttpTransport.send(
                        target,
                        "GET",
                        Map.of("User-Agent", "Astral-PluginCatalog/2", "Accept-Encoding", "identity"),
                        null,
                        Duration.ofNanos(remaining),
                        LIMIT,
                        ignored -> approved);
            } catch (QtPluginDns.ResolutionFailure failure) {
                throw new DownloadError(hop, failure.getMessage());
            } catch (IOException failure) {
                String reason = switch (String.valueOf(failure.getMessage())) {
                    case "HTTP 请求超时" -> "请求超时";
                    case "HTTP 地址解析繁忙" -> "域名解析繁忙，请稍后重试";
                    case "HTTP 目标没有获准的地址", "HTTP 目标地址未获批准或无法解析" -> "地址未通过公网校验";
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
            throw new QtException(error.getMessage());
        } catch (IOException | IllegalArgumentException error) {
            throw new QtException("服务器无法连接 CNB，请检查后端容器的网络连接");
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
            if (item.has("seal")
                    || item.has("proof")
                    || item.has("receipt")
                    || item.has("grant")
                    || item.has("recipient")) {
                verifyReceipt(item);
            }
            QtPluginEntry entry = entry(item);
            require(ids.add(entry.id()), "插件重复");
            entries.add(entry);
        }
        return List.copyOf(entries);
    }

    // An issuer-signed public receipt binds metadata and the ciphertext digest.
    // The original signed bytes are retained for every later authorization.
    private void verifyReceipt(JsonNode item) {
        require(ENCRYPTED.equals(string(item, "seal", 16)), "不支持的官方插件加密格式");
        require(
                string(item, "file", 100).equals(string(item, "id", 80) + ".qtplugin")
                        && string(item, "keyId", 32).matches("[0-9a-f]{32}")
                        && string(item, "revision", 64).matches("[0-9a-f]{64}"),
                "官方密文目录字段无效");
        if (item.has("recipient") || item.has("grant")) {
            require(
                    string(item, "recipient", 64).matches("[a-f0-9]{64}")
                            && string(item, "grant", 344).matches("[a-zA-Z0-9+/]{342}=="),
                    "官方授权信封无效");
        }
        String proof = string(item, "proof", 65536);
        String receipt = string(item, "receipt", 88);
        try {
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(signer);
            verifier.update((RECEIPT_DOMAIN + proof).getBytes(StandardCharsets.UTF_8));
            byte[] signature = Base64.getDecoder().decode(receipt);
            require(
                    signature.length == 64
                            && Base64.getEncoder().encodeToString(signature).equals(receipt)
                            && verifier.verify(signature),
                    "官方密文目录签名无效");
            var signed = mapper.readTree(proof);
            var published = (tools.jackson.databind.node.ObjectNode) item.deepCopy();
            published.remove("proof");
            published.remove("receipt");
            require(published.equals(signed), "官方密文目录与签名不符");
        } catch (QtException e) {
            throw e;
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new QtException("官方密文目录签名无效");
        }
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
                List.of(),
                item.has("seal") ? ENCRYPTED : null,
                null,
                item.has("grant")
                        ? new QtPluginEntry.Envelope(string(item, "proof", 65536), string(item, "receipt", 88))
                        : null);
    }

    public QtPluginEntry verified(String tag, String id, String hash) {
        QtPluginEntry row = list(tag).stream()
                .filter(entry -> entry.id().equals(id) && entry.sha256().equals(hash))
                .findFirst()
                .orElseThrow(() -> new QtException("插件已变化，请重新预览目录"));
        byte[] bytes = readOfficial(row.url());
        if (ENCRYPTED.equals(row.seal())) {
            byte[] payload = verifyEncryptedFile(row, bytes);
            if (row.envelope() != null) verifyInner(row, payload);
            return row;
        }
        QtPluginEntry signed = verifyFile(bytes);
        require(signed.equals(row), "目录与签名清单不符");
        return signed;
    }

    private static byte[] verifyEncryptedFile(QtPluginEntry entry, byte[] bytes) {
        require(bytes.length == entry.size() && bytes.length <= LIMIT, "密文插件大小与目录不符");
        try {
            String hash = HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            require(entry.sha256().equals(hash), "密文插件摘要与目录不符");
            String text = new String(bytes, StandardCharsets.US_ASCII);
            require(text.startsWith(ENCRYPTED + "."), "官方插件缺少加密标识");
            String payload = text.substring(ENCRYPTED.length() + 1);
            byte[] decoded = Base64.getUrlDecoder().decode(payload);
            require(
                    decoded.length > 28
                            && Base64.getUrlEncoder()
                                    .withoutPadding()
                                    .encodeToString(decoded)
                                    .equals(payload),
                    "官方插件密文格式无效");
            return decoded;
        } catch (GeneralSecurityException | IllegalArgumentException invalid) {
            throw new QtException("无法验证官方插件密文");
        }
    }

    private byte[] openEnvelope(QtPluginEntry row) {
        require(ENCRYPTED.equals(row.seal()) && row.envelope() != null && keys != null, "此插件缺少发行授权");
        try {
            // Only a signed, exact release row can be used. The client supplies no RSA ciphertext.
            var signed = (tools.jackson.databind.node.ObjectNode)
                    mapper.readTree(row.envelope().proof());
            signed.put("proof", row.envelope().proof());
            signed.put("receipt", row.envelope().receipt());
            verifyReceipt(signed);
            require(row.equals(entry(signed)), "授权与发行记录不符");
            byte[] publicKey = Base64.getDecoder().decode(keys.getPublicKeyBase64());
            var recipient = HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(publicKey));
            require(recipient.equals(string(signed, "recipient", 64)), "授权服务密钥与发行版本不匹配，请核对原有数据卷");
            String grant = string(signed, "grant", 344);
            byte[] envelope = Base64.getDecoder().decode(grant);
            require(Base64.getEncoder().encodeToString(envelope).equals(grant), "授权信封无效");
            return keys.unwrapPluginKey(envelope, row.sha256());
        } catch (QtException e) {
            throw e;
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new QtException("无法验证官方插件授权");
        }
    }

    private void verifyInner(QtPluginEntry row, byte[] payload) {
        byte[] key = openEnvelope(row);
        byte[] clear = null;
        try {
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, payload, 0, 12));
            cipher.updateAAD("QuietMusic/qtplugin/A256GCM/v1".getBytes(StandardCharsets.US_ASCII));
            clear = cipher.doFinal(payload, 12, payload.length - 12);
            var inner = verifyFile(clear);
            require(
                    row.id().equals(inner.id())
                            && row.name().equals(inner.name())
                            && row.versionCode() == inner.versionCode()
                            && row.versionName().equals(inner.versionName())
                            && row.systems().equals(inner.systems())
                            && row.permissions().equals(inner.permissions())
                            && row.notes().equals(inner.notes()),
                    "密文插件与签名清单不符");
        } catch (GeneralSecurityException e) {
            throw new QtException("无法验证官方插件密文");
        } finally {
            Arrays.fill(key, (byte) 0);
            if (clear != null) Arrays.fill(clear, (byte) 0);
        }
    }

    void checkRecipient(QtPluginEntry row) {
        if (row.envelope() != null) Arrays.fill(openEnvelope(row), (byte) 0);
    }

    QtPluginGrantVo authorize(QtPluginEntry row, String clientKey) {
        byte[] key = openEnvelope(row);
        try {
            return QtPluginGrant.issue(row, clientKey, key);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new QtException("无法为当前设备签发插件授权");
        } finally {
            Arrays.fill(key, (byte) 0);
        }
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
            require(!text.startsWith(ENCRYPTED + "."), "加密插件需核对发行签名，请填写发行标签并从官方目录导入");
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
            require(
                    header.isObject()
                            && !header.has("url")
                            && !header.has("size")
                            && !header.has("sha256")
                            && !header.has("seal")
                            && !header.has("recipient")
                            && !header.has("grant"),
                    "插件头不合法");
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
