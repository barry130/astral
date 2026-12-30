package com.astral.qt.dto.vo;

/** One ephemeral P-256 public key and a nonce || ciphertext || tag, in standard Base64. */
public record QtPluginGrantVo(String publicKey, String wrapped) {}
