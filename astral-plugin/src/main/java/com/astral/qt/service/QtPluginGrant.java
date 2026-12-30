package com.astral.qt.service;

import com.astral.qt.dto.vo.QtPluginEntry;
import com.astral.qt.dto.vo.QtPluginGrantVo;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.KDF;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.HKDFParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Re-wrap one eligible file key for the requesting device. No reusable unlock code in HTTP responses. */
final class QtPluginGrant {
    private static final byte[] P256_SPKI =
            HexFormat.of().parseHex("3059301306072a8648ce3d020106082a8648ce3d030107034200");
    private static final SecureRandom RANDOM = new SecureRandom();

    private QtPluginGrant() {}

    static QtPluginGrantVo issue(QtPluginEntry entry, String publicKey, byte[] fileKey)
            throws GeneralSecurityException {
        var base64 = Base64.getEncoder();
        byte[] point = Base64.getDecoder().decode(publicKey);
        if (point.length != 65 || point[0] != 4 || !base64.encodeToString(point).equals(publicKey)) {
            throw new GeneralSecurityException("invalid client key");
        }
        byte[] encoded = Arrays.copyOf(P256_SPKI, P256_SPKI.length + point.length);
        System.arraycopy(point, 0, encoded, P256_SPKI.length, point.length);
        var client = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(encoded));
        var generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        var pair = generator.generateKeyPair();
        var agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(pair.getPrivate());
        agreement.doPhase(client, true);
        byte[] context = ("QuietMusic/official/device/v1\n" + entry.id() + "\n" + entry.versionCode() + "\n"
                        + entry.sha256())
                .getBytes(StandardCharsets.US_ASCII);
        byte[] shared = agreement.generateSecret();
        byte[] wrapping = null;
        try {
            var spec = HKDFParameterSpec.ofExtract()
                    .addIKM(shared)
                    .addSalt(HexFormat.of().parseHex(entry.sha256()))
                    .thenExpand(context, 32);
            wrapping = KDF.getInstance("HKDF-SHA256").deriveData(spec);
            byte[] nonce = new byte[12];
            RANDOM.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(wrapping, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(context);
            byte[] sealed = Arrays.copyOf(nonce, nonce.length + cipher.getOutputSize(fileKey.length));
            cipher.doFinal(fileKey, 0, fileKey.length, sealed, nonce.length);
            byte[] spki = pair.getPublic().getEncoded();
            byte[] server = Arrays.copyOfRange(spki, P256_SPKI.length, spki.length);
            return new QtPluginGrantVo(base64.encodeToString(server), base64.encodeToString(sealed));
        } finally {
            Arrays.fill(shared, (byte) 0);
            if (wrapping != null) Arrays.fill(wrapping, (byte) 0);
        }
    }
}
