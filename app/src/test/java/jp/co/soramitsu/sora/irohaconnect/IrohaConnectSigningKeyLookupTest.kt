package jp.co.soramitsu.sora.irohaconnect

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class IrohaConnectSigningKeyLookupTest {
    private val lookup = IrohaConnectSigningKeyLookup()
    private val key = "ed0120" + "AB".repeat(32)

    @Test fun `canonical account signing key accepts either field order`() {
        val sample = "{\n  \"public_key\": \"$key\",\n  \"generation\": 1\n}"
        val state = lookup.parse(sample)
        assertEquals(1L, state.generation)
        assertArrayEquals(ByteArray(32) { 0xab.toByte() }, state.publicKey)
        assertEquals(4294967295L, lookup.parse("""{"generation":4294967295,"public_key":"$key"}""").generation)
    }

    @Test fun `no duplicate generation or ambiguous public key is accepted`() {
        val valid = """{"generation":1,"public_key":"$key"}"""
        listOf(
            valid + "extra", valid.replace("AB", "ab"), valid.replace("ed0120", "ed01"),
            valid.replace(":1,", ":1,\"generation\":2,"), valid.replace(":1,", ":1.0,"),
            valid.replace(":1,", ":01,"), valid.replace(":1,", ":4294967296,"),
            valid.replace(":1,", ":-1,"), valid.replace(":1,", ":1,\"unknown\":0,"),
            valid.replace(":1,", ":1,\"public_key\":\"$key\","),
            valid.replace("public_key", "publicKey"),
        ).forEach { json ->
            assertThrows(IllegalArgumentException::class.java) { lookup.parse(json) }
        }
    }
}
