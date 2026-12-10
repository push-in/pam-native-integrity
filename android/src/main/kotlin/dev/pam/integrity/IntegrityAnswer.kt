package dev.pam.integrity

import dev.pam.nativeapp.protocol.WireMap
import dev.pam.nativeapp.protocol.WireValue

/** The module's answer to one call, in the wire values of pam-native.idl.json (IntegrityAnswer). */
internal data class IntegrityAnswer(
    val status: Status,
    val value: String? = null,
    val supported: Boolean? = null,
    val error: String? = null,
    val code: Int? = null,
) {
    enum class Status(val wire: Long) {
        DONE(1),
        UNAVAILABLE(2),
        FAILED(3),
    }

    fun encode(): ByteArray = WireMap.encode(
        buildMap {
            put("status", WireValue.Integer(status.wire))
            value?.let { put("value", WireValue.Text(it)) }
            supported?.let { put("supported", WireValue.Flag(it)) }
            error?.let { put("error", WireValue.Text(it)) }
            code?.let { put("code", WireValue.Integer(it.toLong())) }
        },
    )

    companion object {
        /** Plugin reasons, the Integrity::ERROR_* constants in PHP. */
        const val OTHER_PLATFORM = "otherPlatform"
        const val NOT_PREPARED = "notPrepared"
        const val UNEXPECTED = "unexpectedError"

        fun done(value: String? = null) = IntegrityAnswer(Status.DONE, value = value)

        fun unavailable(error: String, code: Int = 0) = IntegrityAnswer(Status.UNAVAILABLE, error = error, code = code)

        fun failed(error: String, code: Int = 0) = IntegrityAnswer(Status.FAILED, error = error, code = code)
    }
}
