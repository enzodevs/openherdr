package dev.cambraia.openherdr.ssh

import com.jcraft.jsch.JSch
import com.jcraft.jsch.bc.MLKEM768
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android has no JCE ML-KEM, so JSch's `mlkem768x25519-sha256` depends on BouncyCastle on the classpath.
 * Without it JSch silently drops the hybrid KEX and negotiates classical `curve25519-sha256`.
 */
class PostQuantumKexTest {
    @Test
    fun `mlkem768x25519 is offered first and backed by BouncyCastle`() {
        assertTrue(JSch.getConfig("kex").startsWith("mlkem768x25519-sha256,"))
        assertEquals(MLKEM768::class.java.name, JSch.getConfig("mlkem768"))

        val kem = MLKEM768().apply { init() }
        assertEquals(1184, kem.publicKey.size)
    }
}
