package dev.pam.integrity

import android.os.Bundle
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import dev.pam.nativeapp.modules.ModuleResultStatus
import dev.pam.nativeapp.protocol.WireMap
import dev.pam.nativeapp.protocol.WireValue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The real module and the real Play Integrity library on a device. The CI
 * emulator is a `google_apis` image: Play services, no Play Store. There Play
 * must answer with a typed error, never a crash or silence
 * (push-in/pam-team#408, criterion 2). The answers are also reported as
 * instrumentation status, so the run shows what Play said.
 */
class IntegrityModuleDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val module = IntegrityModule(instrumentation.targetContext)

    private fun call(method: String, payload: Map<String, WireValue>): Map<String, WireValue> {
        val done = CountDownLatch(1)
        var status: ModuleResultStatus? = null
        var result = ByteArray(0)
        module.invoke(method, WireMap.encode(payload)) { answerStatus, bytes ->
            status = answerStatus
            result = bytes
            done.countDown()
        }
        // Google recommends a one-minute timeout for prepareIntegrityToken.
        assertTrue("$method answered within 60 s", done.await(60, TimeUnit.SECONDS))
        assertEquals("$method: ${String(result)}", ModuleResultStatus.SUCCESS, status)
        val answer = WireMap.decode(result)
        Log.i("PamIntegrity", "$method -> $answer")
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "PAM integrity: $method -> $answer\n") })
        return answer
    }

    @Test
    fun withoutThePlayStorePrepareIsATypedUnavailableAnswer() {
        val answer = call("prepare", mapOf("cloudProjectNumber" to WireValue.Integer(PROJECT)))

        // The whole answer in the message: the job log shows nothing else of what Play said.
        assertEquals("prepare answered $answer", WireValue.Integer(2), answer["status"])
        val error = (answer["error"] as WireValue.Text).value
        // Play 1.6.0 says CANNOT_BIND_TO_SERVICE there (run 49157396152); the module makes it unavailable.
        assertTrue("Play's reason: $answer", error in setOf("CANNOT_BIND_TO_SERVICE", "PLAY_STORE_NOT_FOUND", "API_NOT_AVAILABLE", "PLAY_SERVICES_NOT_FOUND"))
        assertTrue("Play's code: ${answer["code"]}", ((answer["code"] as WireValue.Integer).value) < 0)
    }

    @Test
    fun theEmulatorHasNoPlayStore() {
        // The premise of the test above: a google_apis image, not google_apis_playstore.
        assertEquals(false, playStoreInstalled(instrumentation.targetContext))
    }

    @Test
    fun aTokenWithoutAPrepareThatWorkedIsNotPrepared() {
        val answer = call("requestToken", mapOf("requestHash" to WireValue.Text("aGFzaA==")))

        assertEquals("requestToken answered $answer", WireValue.Integer(3), answer["status"])
        assertEquals("requestToken answered $answer", WireValue.Text("notPrepared"), answer["error"])
    }

    @Test
    fun androidSaysItIsSupportedAndRefusesAppAttest() {
        assertEquals(WireValue.Flag(true), call("isSupported", emptyMap())["supported"])
        val key = call("generateKey", emptyMap())
        assertEquals("generateKey answered $key", WireValue.Integer(2), key["status"])
        assertEquals("generateKey answered $key", WireValue.Text("otherPlatform"), key["error"])
    }

    private companion object {
        /** Any positive number: without the Play Store, Play stops before checking the project. */
        const val PROJECT = 123456789012L
    }
}
