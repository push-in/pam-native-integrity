package dev.pam.integrity

import com.google.android.gms.common.api.ApiException
import com.google.android.gms.tasks.Task
import com.google.android.play.core.integrity.StandardIntegrityException
import com.google.android.play.core.integrity.StandardIntegrityManager
import com.google.android.play.core.integrity.StandardIntegrityManager.PrepareIntegrityTokenRequest
import com.google.android.play.core.integrity.StandardIntegrityManager.StandardIntegrityTokenProvider
import com.google.android.play.core.integrity.StandardIntegrityManager.StandardIntegrityTokenRequest
import com.google.android.play.core.integrity.model.StandardIntegrityErrorCode
import java.util.concurrent.Executor

/**
 * Play Integrity's standard request: prepare a token provider once, then ask
 * it for tokens bound to a request hash. When Play says the provider expired
 * (INTEGRITY_TOKEN_PROVIDER_INVALID), the flow prepares again with the same
 * cloud project number and asks once more, as Google recommends.
 *
 * Every Play callback, and so every answer, runs on [executor]; the module
 * calls in on that same thread (the main thread), which keeps the provider
 * confined to it.
 *
 * [playStoreInstalled] is asked only when Play could not bind to its service,
 * to tell a device without the Play Store from a transient failure.
 */
internal class PlayIntegrityFlow(
    private val manager: () -> StandardIntegrityManager,
    private val playStoreInstalled: () -> Boolean,
    private val executor: Executor,
) {
    private var provider: StandardIntegrityTokenProvider? = null
    private var cloudProjectNumber: Long? = null

    fun prepare(cloudProjectNumber: Long, onAnswer: (IntegrityAnswer) -> Unit) {
        prepareProvider(cloudProjectNumber, onAnswer) { onAnswer(IntegrityAnswer.done()) }
    }

    fun requestToken(requestHash: String, onAnswer: (IntegrityAnswer) -> Unit) {
        val prepared = provider ?: return onAnswer(IntegrityAnswer.failed(IntegrityAnswer.NOT_PREPARED))
        request(prepared, requestHash, preparedAgain = false, onAnswer)
    }

    private fun request(
        prepared: StandardIntegrityTokenProvider,
        requestHash: String,
        preparedAgain: Boolean,
        onAnswer: (IntegrityAnswer) -> Unit,
    ) {
        val tokenRequest = StandardIntegrityTokenRequest.builder().setRequestHash(requestHash).build()
        prepared.request(tokenRequest).then(onAnswer) { token, error ->
            val number = cloudProjectNumber
            if (error is StandardIntegrityException &&
                error.errorCode == StandardIntegrityErrorCode.INTEGRITY_TOKEN_PROVIDER_INVALID &&
                !preparedAgain && number != null
            ) {
                if (provider === prepared) provider = null
                prepareProvider(number, onAnswer) { fresh -> request(fresh, requestHash, preparedAgain = true, onAnswer) }
            } else if (token != null) {
                val value = token.token()
                onAnswer(if (value.isNullOrEmpty()) IntegrityAnswer.failed(IntegrityAnswer.UNEXPECTED) else IntegrityAnswer.done(value))
            } else {
                onAnswer(answerFor(error, playStoreInstalled))
            }
        }
    }

    private fun prepareProvider(
        number: Long,
        onAnswer: (IntegrityAnswer) -> Unit,
        next: (StandardIntegrityTokenProvider) -> Unit,
    ) {
        val prepareRequest = PrepareIntegrityTokenRequest.builder().setCloudProjectNumber(number).build()
        val task = try {
            manager().prepareIntegrityToken(prepareRequest)
        } catch (error: RuntimeException) {
            return onAnswer(answerFor(error, playStoreInstalled))
        }
        task.then(onAnswer) { prepared, error ->
            if (prepared == null) {
                onAnswer(answerFor(error, playStoreInstalled))
            } else {
                provider = prepared
                cloudProjectNumber = number
                next(prepared)
            }
        }
    }

    /** Calls [next] with the result or the failure, once, on [executor]; a crash in [next] becomes an answer. */
    private fun <T : Any> Task<T>.then(onAnswer: (IntegrityAnswer) -> Unit, next: (T?, Exception?) -> Unit) {
        addOnCompleteListener(executor) { task ->
            val value = if (task.isSuccessful) task.result else null
            try {
                next(value, if (value == null) task.exception else null)
            } catch (error: RuntimeException) {
                // A Play result outside its documented shape must not crash the app.
                onAnswer(IntegrityAnswer.failed(IntegrityAnswer.UNEXPECTED))
            }
        }
    }

    companion object {
        /** No Play Store, Play services or Play Integrity on this device: asking again will not help. */
        private val UNAVAILABLE = setOf(
            StandardIntegrityErrorCode.API_NOT_AVAILABLE,
            StandardIntegrityErrorCode.PLAY_STORE_NOT_FOUND,
            StandardIntegrityErrorCode.PLAY_SERVICES_NOT_FOUND,
        )

        private val ERROR_NAMES = mapOf(
            StandardIntegrityErrorCode.API_NOT_AVAILABLE to "API_NOT_AVAILABLE",
            StandardIntegrityErrorCode.PLAY_STORE_NOT_FOUND to "PLAY_STORE_NOT_FOUND",
            StandardIntegrityErrorCode.NETWORK_ERROR to "NETWORK_ERROR",
            StandardIntegrityErrorCode.APP_NOT_INSTALLED to "APP_NOT_INSTALLED",
            StandardIntegrityErrorCode.PLAY_SERVICES_NOT_FOUND to "PLAY_SERVICES_NOT_FOUND",
            StandardIntegrityErrorCode.APP_UID_MISMATCH to "APP_UID_MISMATCH",
            StandardIntegrityErrorCode.TOO_MANY_REQUESTS to "TOO_MANY_REQUESTS",
            StandardIntegrityErrorCode.CANNOT_BIND_TO_SERVICE to "CANNOT_BIND_TO_SERVICE",
            StandardIntegrityErrorCode.GOOGLE_SERVER_UNAVAILABLE to "GOOGLE_SERVER_UNAVAILABLE",
            StandardIntegrityErrorCode.PLAY_STORE_VERSION_OUTDATED to "PLAY_STORE_VERSION_OUTDATED",
            StandardIntegrityErrorCode.PLAY_SERVICES_VERSION_OUTDATED to "PLAY_SERVICES_VERSION_OUTDATED",
            StandardIntegrityErrorCode.CLOUD_PROJECT_NUMBER_IS_INVALID to "CLOUD_PROJECT_NUMBER_IS_INVALID",
            StandardIntegrityErrorCode.REQUEST_HASH_TOO_LONG to "REQUEST_HASH_TOO_LONG",
            StandardIntegrityErrorCode.CLIENT_TRANSIENT_ERROR to "CLIENT_TRANSIENT_ERROR",
            StandardIntegrityErrorCode.INTEGRITY_TOKEN_PROVIDER_INVALID to "INTEGRITY_TOKEN_PROVIDER_INVALID",
            StandardIntegrityErrorCode.INTERNAL_ERROR to "INTERNAL_ERROR",
        )

        /**
         * Without the Play Store app, Play Integrity does not say
         * PLAY_STORE_NOT_FOUND: it fails to bind to the Play Store's service and
         * says CANNOT_BIND_TO_SERVICE, the same code Google documents as
         * transient (an outdated Play Store, memory pressure). So that code is
         * unavailable only when the Play Store is not installed and enabled.
         */
        fun answerFor(error: Exception?, playStoreInstalled: () -> Boolean): IntegrityAnswer = when (error) {
            is StandardIntegrityException -> {
                val code = error.errorCode
                val name = ERROR_NAMES[code] ?: "StandardIntegrityErrorCode.$code"
                val unavailable = code in UNAVAILABLE ||
                    (code == StandardIntegrityErrorCode.CANNOT_BIND_TO_SERVICE && !playStoreInstalled())
                if (unavailable) IntegrityAnswer.unavailable(name, code) else IntegrityAnswer.failed(name, code)
            }
            is ApiException -> IntegrityAnswer.failed("ApiException.${error.statusCode}", error.statusCode)
            else -> IntegrityAnswer.failed(IntegrityAnswer.UNEXPECTED)
        }
    }
}
