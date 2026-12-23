package com.amaan.parent.net

import java.security.MessageDigest

fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    val sb = StringBuilder(64)
    for (b in digest) sb.append(String.format("%02x", b))
    return sb.toString()
}
