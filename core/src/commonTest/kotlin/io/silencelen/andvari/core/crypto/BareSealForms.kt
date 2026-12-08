package io.silencelen.andvari.core.crypto

/**
 * A sealed blob written before seals named their algorithm (spec 01 §6.7) is a bare `crypto_box_seal`. The vectors
 * of that time keep those bytes as they were, and a reader now refuses them as `needs_newer_andvari`. [withId01]
 * gives such a seal the id 0x01 in front: the same seal in the form it has today.
 */
internal fun withId01(bare: ByteArray): ByteArray = byteArrayOf(Sealed.X25519_SEALED_BOX.toByte()) + bare
