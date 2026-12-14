package dev.pam.integrity

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.google.android.play.core.integrity.IntegrityManagerFactory
import dev.pam.nativeapp.modules.ModuleCompletion
import dev.pam.nativeapp.modules.ModuleResultStatus
import dev.pam.nativeapp.modules.NativeModule
import dev.pam.nativeapp.protocol.WireMap
import dev.pam.nativeapp.protocol.WireValue

/**
 * The `integrity` module behind Integrity:: on Android: Play Integrity's
 * standard request. Nothing runs until PHP asks; the token goes only to the
 * caller. App Attest methods answer `otherPlatform`.
 */
class IntegrityModule(context: Context) : NativeModule {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val flow by lazy {
        PlayIntegrityFlow(
            { IntegrityManagerFactory.createStandard(appContext) },
            { playStoreInstalled(appContext) },
        ) { task -> main.post(task) }
    }

    override fun invoke(method: String, payload: ByteArray, completion: ModuleCompletion) {
        val values = try {
            WireMap.decode(payload)
        } catch (error: RuntimeException) {
            // IllegalArgumentException or BufferUnderflowException for a malformed payload.
            completion.complete(ModuleResultStatus.FAILURE, "Invalid integrity payload".toByteArray())
            return
        }
        val answer: (IntegrityAnswer) -> Unit = { completion.complete(ModuleResultStatus.SUCCESS, it.encode()) }
        when (method) {
            // Whether Play can answer is only known by asking (see Integrity::isSupported()).
            "isSupported" -> answer(IntegrityAnswer(IntegrityAnswer.Status.DONE, supported = true))
            "prepare" -> {
                val number = (values["cloudProjectNumber"] as? WireValue.Integer)?.value
                if (number == null || number <= 0) return invalid(completion)
                main.post { flow.prepare(number, answer) }
            }
            "requestToken" -> {
                val requestHash = (values["requestHash"] as? WireValue.Text)?.value
                if (requestHash.isNullOrEmpty()) return invalid(completion)
                main.post { flow.requestToken(requestHash, answer) }
            }
            "generateKey", "attestKey", "generateAssertion" ->
                answer(IntegrityAnswer.unavailable(IntegrityAnswer.OTHER_PLATFORM))
            else -> completion.complete(ModuleResultStatus.FAILURE, "Unknown integrity method $method".toByteArray())
        }
    }

    private fun invalid(completion: ModuleCompletion) =
        completion.complete(ModuleResultStatus.FAILURE, "Invalid integrity payload".toByteArray())
}

/** The Play Store app's package; visible to the app through the plugin manifest's `<queries>`. */
internal const val PLAY_STORE_PACKAGE = "com.android.vending"

/** Whether the Play Store app is installed and enabled on this device. */
internal fun playStoreInstalled(context: Context): Boolean {
    val packages = context.packageManager
    val info: ApplicationInfo = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packages.getApplicationInfo(PLAY_STORE_PACKAGE, PackageManager.ApplicationInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packages.getApplicationInfo(PLAY_STORE_PACKAGE, 0)
        }
    } catch (missing: PackageManager.NameNotFoundException) {
        return false
    }
    return info.enabled
}
