package com.astral.qt.service;

import static org.junit.jupiter.api.Assertions.*;

import com.astral.qt.common.QtException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.util.Base64;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class QtPluginCatalogTest {
    private static final String TAG = "plugins-2026122801";
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void verifiesRealEd25519AndBindsEveryPublishedFieldToTheSignedHeader() throws Exception {
        var signer = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var data = mapper.createObjectNode();
        data.put("schema", 4);
        data.put("hostApiVersion", 2);
        data.put("tag", TAG);
        var row = data.putArray("plugins").addObject();
        row.put("id", "quietmusic.wyy");
        row.put("name", "网易云音乐");
        row.put("platform", "wyy");
        row.put("versionCode", 2026122801L);
        row.put("versionName", "2.0.0");
        row.put("apiVersion", 2);
        row.put("format", "script");
        row.putArray("systems").add(1101).add(1106);
        row.putArray("permissions").add("network");
        row.putArray("notes").add("中文🎵");
        String content = "/*__QT_PLUGIN__" + mapper.writeValueAsString(row) + "*/\nvar QuietMusicPlugin = {};\n";
        Signature signature = Signature.getInstance("Ed25519");
        signature.initSign(signer.getPrivate());
        signature.update(content.getBytes(StandardCharsets.UTF_8));
        String sig = Base64.getEncoder().encodeToString(signature.sign());
        byte[] bytes = (content + "/*__QT_SIGN__{\"alg\":\"ed25519\",\"sig\":\"" + sig + "\"}*/\n")
                .getBytes(StandardCharsets.UTF_8);
        String hash =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        String url = QtPluginCatalog.BASE + TAG + "/quietmusic.wyy.qtplugin";
        row.put("url", url);
        row.put("sha256", hash);
        row.put("size", bytes.length);
        var catalog = new QtPluginCatalog(mapper, signer.getPublic(), uri -> {
            if (uri.toString().equals(QtPluginCatalog.BASE + TAG + "/plugins.json"))
                return mapper.writeValueAsBytes(data);
            assertEquals(url, uri.toString());
            return bytes;
        });
        var remote = catalog.verified(TAG, "quietmusic.wyy", hash);
        assertEquals("quietmusic.wyy", remote.id());
        var offline = new QtPluginCatalog(mapper, signer.getPublic(), uri -> fail("local import used network"));
        assertEquals(remote, offline.local(Base64.getEncoder().encodeToString(bytes)));
        assertThrows(QtException.class, () -> offline.local("***"));
        assertThrows(QtException.class, () -> catalog.verified(TAG, "quietmusic.wyy", "a".repeat(64)));
        row.put("name", "目录被修改");
        assertThrows(QtException.class, () -> catalog.verified(TAG, "quietmusic.wyy", hash));
        row.put("name", "网易云音乐");
        bytes[content.indexOf("var") - 20] ^= 1;
        assertThrows(QtException.class, () -> offline.local(Base64.getEncoder().encodeToString(bytes)));
        String modified =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        row.put("sha256", modified);
        assertThrows(QtException.class, () -> catalog.verified(TAG, "quietmusic.wyy", modified));
        row.put("url", "https://example.org/quietmusic.wyy.qtplugin");
        assertThrows(QtException.class, () -> catalog.list(TAG));
    }

    @Test
    void malformedTagsNeverReachTransportAndInvalidCatalogsCannotBeImported() throws Exception {
        var catalog = new QtPluginCatalog(mapper, null, uri -> fail("unexpected network"));
        for (String tag : new String[] {null, "", "plugins-1", "https://example.org", "../latest", TAG + "/x"}) {
            assertThrows(QtException.class, () -> catalog.list(tag));
        }
        for (String text : new String[] {"{}", "{\"schema\":3}", "[]", "{\"schema\":4,\"hostApiVersion\":1}"}) {
            assertThrows(QtException.class, () -> catalog.parse(mapper.readTree(text), TAG));
        }
        assertThrows(QtException.class, () -> catalog.parse(null, TAG));
        assertNotNull(new QtPluginCatalog(mapper));
        var unavailable = new QtPluginCatalog(mapper, null, uri -> {
            throw new java.io.IOException("private network details");
        });
        String message =
                assertThrows(QtException.class, () -> unavailable.list(TAG)).getMessage();
        assertTrue(message.contains("后端容器"));
        assertFalse(message.contains("private network details"));
    }
}
