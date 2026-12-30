package com.astral.qt.service;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

import com.astral.auth.security.RsaKeyManager;
import com.astral.qt.common.QtException;
import com.astral.qt.dto.vo.QtPluginEntry;
import com.astral.qt.dto.vo.QtPluginGrantVo;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

class QtPluginGrantTest {
    private static final String TAG = "plugins-2026123002";
    private static final String FILE = "quietmusic.qq.qtplugin";
    private static final Base64.Encoder BASE64 = Base64.getEncoder();
    private static final Base64.Decoder DECODER = Base64.getDecoder();

    private static RsaKeyManager manager(Path path) throws Exception {
        var manager = new RsaKeyManager(null);
        var location = RsaKeyManager.class.getDeclaredField("keyPath");
        location.setAccessible(true);
        location.set(manager, path.toString());
        manager.init();
        return manager;
    }

    private static String digest(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static String sign(KeyPair issuer, String text) throws Exception {
        var signature = Signature.getInstance("Ed25519");
        signature.initSign(issuer.getPrivate());
        signature.update(text.getBytes(UTF_8));
        return BASE64.encodeToString(signature.sign());
    }

    // Independently consume the wire format using the same extract and single expand block as Android.
    private static byte[] receive(KeyPair device, QtPluginGrantVo response, String hash) throws Exception {
        byte[] encoded = device.getPublic().getEncoded().clone();
        byte[] publicKey = DECODER.decode(response.publicKey());
        assertEquals(65, publicKey.length);
        System.arraycopy(publicKey, 0, encoded, encoded.length - publicKey.length, publicKey.length);
        var server = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(encoded));
        var ecdh = KeyAgreement.getInstance("ECDH");
        ecdh.init(device.getPrivate());
        ecdh.doPhase(server, true);
        var hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec(HexFormat.of().parseHex(hash), "HmacSHA256"));
        hmac.init(new SecretKeySpec(hmac.doFinal(ecdh.generateSecret()), "HmacSHA256"));
        byte[] context = ("QuietMusic/official/device/v1\nquietmusic.qq\n2026123002\n" + hash).getBytes(US_ASCII);
        hmac.update(context);
        hmac.update((byte) 1);
        byte[] payload = DECODER.decode(response.wrapped());
        assertEquals(60, payload.length);
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(
                Cipher.DECRYPT_MODE,
                new SecretKeySpec(hmac.doFinal(), "AES"),
                new GCMParameterSpec(128, payload, 0, 12));
        cipher.updateAAD(context);
        return cipher.doFinal(payload, 12, payload.length - 12);
    }

    @Test
    void importsSignedCiphertextAndAuthorizesOnlyItsRecipientAndRequestedDevice(@TempDir Path root) throws Exception {
        var json = new ObjectMapper();
        var keys = manager(root.resolve("test.pair"));
        var issuer = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var manifest = json.createObjectNode()
                .put("schema", 4)
                .put("hostApiVersion", 2)
                .put("tag", TAG);
        var row = manifest.putArray("plugins").addObject();
        row.put("id", "quietmusic.qq").put("name", "示例").put("platform", "qq").put("format", "script");
        row.put("apiVersion", 2).put("versionCode", 2026123002L).put("versionName", "2.0");
        row.putArray("systems").add(1103);
        row.putArray("permissions").add("network");
        row.putArray("notes").add("自动授权");
        String content = "/*__QT_PLUGIN__" + json.writeValueAsString(row) + "*/\nvar QuietMusicPlugin = {};\n";
        String signed = content + "/*__QT_SIGN__{\"alg\":\"ed25519\",\"sig\":\"" + sign(issuer, content) + "\"}*/\n";
        var generator = KeyGenerator.getInstance("AES");
        generator.init(256);
        var key = generator.generateKey();
        var aes = Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.ENCRYPT_MODE, key);
        aes.updateAAD("QuietMusic/qtplugin/A256GCM/v1".getBytes(US_ASCII));
        byte[] payload = Arrays.copyOf(aes.getIV(), 12 + aes.getOutputSize(signed.getBytes(UTF_8).length));
        System.arraycopy(aes.doFinal(signed.getBytes(UTF_8)), 0, payload, 12, payload.length - 12);
        byte[] file = ("QTENC1." + Base64.getUrlEncoder().withoutPadding().encodeToString(payload)).getBytes(US_ASCII);
        String hash = digest(file);
        byte[] recipient = DECODER.decode(keys.getPublicKeyBase64());
        var rsa = Cipher.getInstance(RsaKeyManager.OAEP_TRANSFORMATION);
        var label = ("QuietMusic/official/grant/v1\n" + hash).getBytes(US_ASCII);
        rsa.init(
                Cipher.ENCRYPT_MODE,
                KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(recipient)),
                new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, new PSource.PSpecified(label)));
        row.put("url", QtPluginCatalog.BASE + TAG + "/" + FILE).put("file", FILE);
        row.put("size", file.length).put("sha256", hash).put("revision", digest(content.getBytes(UTF_8)));
        row.put("seal", "QTENC1").put("keyId", "b".repeat(32));
        row.put("recipient", digest(recipient)).put("grant", BASE64.encodeToString(rsa.doFinal(key.getEncoded())));
        String proof = json.writeValueAsString(row);
        row.put("proof", proof).put("receipt", sign(issuer, "QuietMusic/official/receipt/v1\n" + proof));
        QtPluginCatalog.Download downloads =
                uri -> uri.getPath().endsWith("/plugins.json") ? json.writeValueAsBytes(manifest) : file;
        var catalog = new QtPluginCatalog(json, issuer.getPublic(), downloads, keys);
        var entry = catalog.verified(TAG, "quietmusic.qq", hash);
        var stored = json.readValue(json.writeValueAsString(entry), QtPluginEntry.class);
        assertEquals(1, stored.publicEntry().grantVersion());
        assertFalse(json.writeValueAsString(stored.publicEntry()).contains("receipt"));

        var curve = KeyPairGenerator.getInstance("EC");
        curve.initialize(new ECGenParameterSpec("secp256r1"));
        var client = curve.generateKeyPair();
        byte[] encoded = client.getPublic().getEncoded();
        var point = BASE64.encodeToString(Arrays.copyOfRange(encoded, encoded.length - 65, encoded.length));
        var response = catalog.authorize(stored, point);
        assertArrayEquals(key.getEncoded(), receive(client, response, hash));
        assertNotEquals(response.publicKey(), catalog.authorize(stored, point).publicKey());
        assertThrows(javax.crypto.AEADBadTagException.class, () -> receive(curve.generateKeyPair(), response, hash));
        assertThrows(javax.crypto.AEADBadTagException.class, () -> receive(client, response, "0".repeat(64)));
        assertThrows(QtException.class, () -> catalog.authorize(stored, BASE64.encodeToString(new byte[65])));
        assertThrows(QtException.class, () -> catalog.authorize(stored.publicEntry(), point));
        var other = new QtPluginCatalog(json, issuer.getPublic(), downloads, manager(root.resolve("other.pair")));
        assertThrows(QtException.class, () -> other.verified(TAG, "quietmusic.qq", hash));
        var altered = (tools.jackson.databind.node.ObjectNode) json.readTree(json.writeValueAsString(stored));
        altered.put("name", "更改名称");
        assertThrows(QtException.class, () -> catalog.authorize(json.treeToValue(altered, QtPluginEntry.class), point));
    }
}
