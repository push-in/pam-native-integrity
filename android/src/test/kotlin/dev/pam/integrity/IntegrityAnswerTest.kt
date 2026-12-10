package dev.pam.integrity

import dev.pam.nativeapp.protocol.WireMap
import dev.pam.nativeapp.protocol.WireValue
import org.junit.Assert.assertEquals
import org.junit.Test

/** The answers in the wire values of pam-native.idl.json (IntegrityAnswer). */
class IntegrityAnswerTest {
    @Test
    fun aTokenIsDoneWithItsValue() {
        assertEquals(
            mapOf("status" to WireValue.Integer(1), "value" to WireValue.Text("token")),
            WireMap.decode(IntegrityAnswer.done("token").encode()),
        )
    }

    @Test
    fun supportIsAFlag() {
        assertEquals(
            mapOf("status" to WireValue.Integer(1), "supported" to WireValue.Flag(true)),
            WireMap.decode(IntegrityAnswer(IntegrityAnswer.Status.DONE, supported = true).encode()),
        )
    }

    @Test
    fun failuresCarryTheirNameAndCode() {
        assertEquals(
            mapOf("status" to WireValue.Integer(2), "error" to WireValue.Text("PLAY_STORE_NOT_FOUND"), "code" to WireValue.Integer(-2)),
            WireMap.decode(IntegrityAnswer.unavailable("PLAY_STORE_NOT_FOUND", -2).encode()),
        )
        assertEquals(
            mapOf("status" to WireValue.Integer(3), "error" to WireValue.Text("notPrepared"), "code" to WireValue.Integer(0)),
            WireMap.decode(IntegrityAnswer.failed(IntegrityAnswer.NOT_PREPARED).encode()),
        )
    }
}
