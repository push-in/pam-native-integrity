package dev.pam.integrity

import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Status
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.android.play.core.integrity.StandardIntegrityException
import com.google.android.play.core.integrity.StandardIntegrityManager
import com.google.android.play.core.integrity.StandardIntegrityManager.PrepareIntegrityTokenRequest
import com.google.android.play.core.integrity.StandardIntegrityManager.StandardIntegrityDialogRequest
import com.google.android.play.core.integrity.StandardIntegrityManager.StandardIntegrityToken
import com.google.android.play.core.integrity.StandardIntegrityManager.StandardIntegrityTokenProvider
import com.google.android.play.core.integrity.StandardIntegrityManager.StandardIntegrityTokenRequest
import com.google.android.play.core.integrity.model.StandardIntegrityErrorCode
import dev.pam.integrity.IntegrityAnswer.Status as AnswerStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The standard request flow against a scripted StandardIntegrityManager
 * (Play Integrity 1.6.0 ships no fake). Tasks are real Play services tasks;
 * the executor runs callbacks inline, as the main thread would one by one.
 */
class PlayIntegrityFlowTest {
    private val prepares = ArrayDeque<() -> Task<StandardIntegrityTokenProvider>>()
    private val preparedNumbers = mutableListOf<Long>()
    private val play = object : StandardIntegrityManager {
        override fun prepareIntegrityToken(request: PrepareIntegrityTokenRequest): Task<StandardIntegrityTokenProvider> {
            // 1.6.0 exposes the project number only as the obfuscated b(): a rename fails these tests loudly.
            preparedNumbers.add(request.b())
            return prepares.removeFirst()()
        }

        override fun showDialog(request: StandardIntegrityDialogRequest): Task<Int> = throw UnsupportedOperationException()
    }
    private var playStore = true
    private val flow = PlayIntegrityFlow({ play }, { playStore }) { it.run() }

    /** A provider that answers each token request with the next scripted result, and records the hashes. */
    private class Provider(vararg results: () -> Task<StandardIntegrityToken>) : StandardIntegrityTokenProvider {
        private val results = ArrayDeque(results.toList())
        val hashes = mutableListOf<String?>()

        override fun request(request: StandardIntegrityTokenRequest): Task<StandardIntegrityToken> {
            hashes.add(request.requestHash())
            return results.removeFirst()()
        }
    }

    private fun token(value: String?): () -> Task<StandardIntegrityToken> = {
        Tasks.forResult(object : StandardIntegrityToken() {
            override fun token(): String? = value

            override fun showDialog(activity: android.app.Activity, type: Int): Task<Int> = throw UnsupportedOperationException()
        })
    }

    private fun <T> playError(code: Int): () -> Task<T> = { Tasks.forException(standardException(code)) }

    private fun prepared(provider: StandardIntegrityTokenProvider) {
        prepares.addLast { Tasks.forResult(provider) }
    }

    private fun prepare(number: Long = PROJECT): List<IntegrityAnswer> {
        val answers = mutableListOf<IntegrityAnswer>()
        flow.prepare(number) { answers += it }
        return answers
    }

    private fun requestToken(hash: String = "aGFzaA=="): List<IntegrityAnswer> {
        val answers = mutableListOf<IntegrityAnswer>()
        flow.requestToken(hash) { answers += it }
        return answers
    }

    @Test
    fun preparesWithTheProjectNumberThenBindsTokensToTheRequestHash() {
        val provider = Provider(token("token-1"))
        prepared(provider)

        assertEquals(listOf(IntegrityAnswer.done()), prepare())
        assertEquals(listOf(IntegrityAnswer.done("token-1")), requestToken("cmVxdWVzdA=="))
        assertEquals(listOf(PROJECT), preparedNumbers)
        assertEquals(listOf("cmVxdWVzdA=="), provider.hashes)
    }

    @Test
    fun aTokenBeforeAnyPrepareIsNotPrepared() {
        assertEquals(listOf(IntegrityAnswer.failed(IntegrityAnswer.NOT_PREPARED)), requestToken())
        assertEquals(emptyList<Long>(), preparedNumbers)
    }

    @Test
    fun aFailedPrepareLeavesNothingPrepared() {
        prepares.addLast(playError(StandardIntegrityErrorCode.CLOUD_PROJECT_NUMBER_IS_INVALID))

        assertEquals(listOf(IntegrityAnswer.failed("CLOUD_PROJECT_NUMBER_IS_INVALID", -16)), prepare())
        assertEquals(listOf(IntegrityAnswer.failed(IntegrityAnswer.NOT_PREPARED)), requestToken())
    }

    @Test
    fun noPlayStoreIsUnavailableWithPlaysCode() {
        prepares.addLast(playError(StandardIntegrityErrorCode.PLAY_STORE_NOT_FOUND))
        assertEquals(listOf(IntegrityAnswer.unavailable("PLAY_STORE_NOT_FOUND", -2)), prepare())

        prepares.addLast(playError(StandardIntegrityErrorCode.API_NOT_AVAILABLE))
        assertEquals(listOf(IntegrityAnswer.unavailable("API_NOT_AVAILABLE", -1)), prepare())
    }

    @Test
    fun anExpiredProviderIsPreparedAgainOnceWithTheSameProject() {
        val expired = Provider(playError(StandardIntegrityErrorCode.INTEGRITY_TOKEN_PROVIDER_INVALID))
        val fresh = Provider(token("token-2"), token("token-3"))
        prepared(expired)
        prepared(fresh)
        prepare(4242L)

        assertEquals(listOf(IntegrityAnswer.done("token-2")), requestToken("aGFzaA=="))
        assertEquals(listOf(4242L, 4242L), preparedNumbers)
        assertEquals(listOf("aGFzaA=="), expired.hashes)
        assertEquals(listOf("aGFzaA=="), fresh.hashes)
        // The fresh provider stays for the next token.
        assertEquals(listOf(IntegrityAnswer.done("token-3")), requestToken())
        assertEquals(2, preparedNumbers.size)
    }

    @Test
    fun aProviderThatExpiresAgainAfterThePrepareIsReportedNotRetriedForever() {
        val invalid = StandardIntegrityErrorCode.INTEGRITY_TOKEN_PROVIDER_INVALID
        prepared(Provider(playError(invalid)))
        prepared(Provider(playError(invalid)))
        prepare()

        assertEquals(listOf(IntegrityAnswer.failed("INTEGRITY_TOKEN_PROVIDER_INVALID", invalid)), requestToken())
        assertEquals(2, preparedNumbers.size)
    }

    @Test
    fun aFailedPrepareAgainIsTheAnswer() {
        prepared(Provider(playError(StandardIntegrityErrorCode.INTEGRITY_TOKEN_PROVIDER_INVALID)))
        prepares.addLast(playError(StandardIntegrityErrorCode.NETWORK_ERROR))
        prepare()

        assertEquals(listOf(IntegrityAnswer.failed("NETWORK_ERROR", -3)), requestToken())
        assertEquals(listOf(IntegrityAnswer.failed(IntegrityAnswer.NOT_PREPARED)), requestToken())
    }

    @Test
    fun otherTokenErrorsKeepTheProvider() {
        val provider = Provider(playError(StandardIntegrityErrorCode.TOO_MANY_REQUESTS), token("token-4"))
        prepared(provider)
        prepare()

        assertEquals(listOf(IntegrityAnswer.failed("TOO_MANY_REQUESTS", -8)), requestToken())
        assertEquals(listOf(IntegrityAnswer.done("token-4")), requestToken())
        assertEquals(1, preparedNumbers.size)
    }

    @Test
    fun aTokenAnsweredLaterStillReachesTheCaller() {
        val pending = TaskCompletionSource<StandardIntegrityToken>()
        prepared(Provider({ pending.task }))
        prepare()

        val answers = requestToken()
        assertEquals(emptyList<IntegrityAnswer>(), answers)
        token("late")().result.let { pending.setResult(it) }
        assertEquals(listOf(IntegrityAnswer.done("late")), answers)
    }

    @Test
    fun anEmptyTokenOrAFailureOutsidePlaysTypesIsUnexpected() {
        prepared(Provider(token(""), { Tasks.forException(IllegalStateException("boom")) }))
        prepare()

        assertEquals(listOf(IntegrityAnswer.failed(IntegrityAnswer.UNEXPECTED)), requestToken())
        assertEquals(listOf(IntegrityAnswer.failed(IntegrityAnswer.UNEXPECTED)), requestToken())
    }

    @Test
    fun aManagerThatThrowsAnswersInsteadOfCrashing() {
        val broken = PlayIntegrityFlow({ throw IllegalStateException("no Play") }, { true }) { it.run() }
        val answers = mutableListOf<IntegrityAnswer>()
        broken.prepare(PROJECT) { answers += it }
        assertEquals(listOf(IntegrityAnswer.failed(IntegrityAnswer.UNEXPECTED)), answers)
    }

    @Test
    fun errorNamesFollowPlaysCodes() {
        assertEquals(IntegrityAnswer.failed("GOOGLE_SERVER_UNAVAILABLE", -12), PlayIntegrityFlow.answerFor(standardException(-12), installed))
        assertEquals(IntegrityAnswer.unavailable("PLAY_SERVICES_NOT_FOUND", -6), PlayIntegrityFlow.answerFor(standardException(-6), installed))
        assertEquals(IntegrityAnswer.failed("StandardIntegrityErrorCode.-77", -77), PlayIntegrityFlow.answerFor(standardException(-77), installed))
        assertEquals(IntegrityAnswer.failed("ApiException.8", 8), PlayIntegrityFlow.answerFor(ApiException(Status(8)), installed))
        assertEquals(IntegrityAnswer.failed(IntegrityAnswer.UNEXPECTED), PlayIntegrityFlow.answerFor(null, installed))
        assertEquals(AnswerStatus.UNAVAILABLE, PlayIntegrityFlow.answerFor(standardException(-1), installed).status)
    }

    @Test
    fun cannotBindIsUnavailableOnlyWithoutThePlayStore() {
        // What Play said on the google_apis emulator (no Play Store), run 49157396152.
        playStore = false
        prepares.addLast(playError(StandardIntegrityErrorCode.CANNOT_BIND_TO_SERVICE))
        assertEquals(listOf(IntegrityAnswer.unavailable("CANNOT_BIND_TO_SERVICE", -9)), prepare())

        // With the Play Store, Google documents the code as transient: retry with backoff.
        playStore = true
        prepares.addLast(playError(StandardIntegrityErrorCode.CANNOT_BIND_TO_SERVICE))
        assertEquals(listOf(IntegrityAnswer.failed("CANNOT_BIND_TO_SERVICE", -9)), prepare())

        // Other codes never ask, and do not change without the Play Store.
        var asked = false
        val absent = { asked = true; false }
        assertEquals(IntegrityAnswer.failed("NETWORK_ERROR", -3), PlayIntegrityFlow.answerFor(standardException(-3), absent))
        assertEquals(false, asked)
    }

    @Test
    fun aTokenRequestThatCannotBindAlsoAsksForThePlayStore() {
        prepared(Provider(playError(StandardIntegrityErrorCode.CANNOT_BIND_TO_SERVICE)))
        prepare()
        playStore = false

        assertEquals(listOf(IntegrityAnswer.unavailable("CANNOT_BIND_TO_SERVICE", -9)), requestToken())
    }

    private companion object {
        val installed = { true }
        const val PROJECT = 123456789012L

        /** Play's own exception; its constructor is package-private in 1.6.0. */
        fun standardException(code: Int): StandardIntegrityException =
            StandardIntegrityException::class.java
                .getDeclaredConstructor(Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, Throwable::class.java)
                .apply { isAccessible = true }
                .newInstance(code, false, null)
    }
}
