package app.ioniq5.bluelink

import android.app.Activity
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout

/** The fingerprint lock on the way into the app: a cover over everything until the fingerprint (or the phone's
 *  screen-lock PIN) is given. It locks again when the app has been away for more than a minute, so a trip to
 *  maps or the share sheet doesn't ask again. A phone with no fingerprint or screen lock set up isn't locked. */
class Gate(private val a: Activity, root: FrameLayout) {
    companion object {
        private var unlockedAt = 0L      // while the app process lives: when it was last unlocked
        private var awaySince = 0L       // when it last went to the background
        private const val GRACE = 60_000L
    }

    private var prompting = false
    /** run once the app is open: unlocked, or not locked at all */
    var onOpen: () -> Unit = {}
    private val cover = FrameLayout(a).apply {
        setBackgroundColor(C.BLACK); isClickable = true; visibility = View.GONE
        val col = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(a.text("IONLINK", 26f, C.TXT, 300, 0.11f))
            addView(a.text("locked", 13f, C.DIM).apply { setPadding(0, a.dp(6f), 0, a.dp(26f)) })
            addView(Btn(a, "Unlock with fingerprint", C.CYAN, key = "gate") { prompt() }, LinearLayout.LayoutParams(a.dp(240f), -2))
        }
        addView(col, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    }

    init { root.addView(cover, FrameLayout.LayoutParams(-1, -1)) }

    private val canLock get() = a.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
        ?.canAuthenticate(BIOMETRIC_STRONG or DEVICE_CREDENTIAL) == android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS

    val locked get() = cover.visibility == View.VISIBLE

    /** on the way in: cover the app and ask, unless it was unlocked and away for under a minute */
    fun onStart() {
        cover.bringToFront()
        val now = System.currentTimeMillis()
        val fresh = unlockedAt > 0 && (awaySince == 0L || now - awaySince < GRACE)
        if (fresh || !canLock) { cover.visibility = View.GONE; onOpen(); return }
        cover.visibility = View.VISIBLE
        prompt()
    }

    fun onStop() { if (!prompting) awaySince = System.currentTimeMillis() }

    private fun prompt() {
        if (prompting) return
        prompting = true
        BiometricPrompt.Builder(a).setTitle("Unlock Ionlink").setSubtitle("Your car's controls and location")
            .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL).build()
            .authenticate(CancellationSignal(), a.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    prompting = false; unlockedAt = System.currentTimeMillis(); awaySince = 0L; cover.visibility = View.GONE; onOpen()
                }
                // cancelled or too many tries: stay covered, with the button to try again
                override fun onAuthenticationError(code: Int, msg: CharSequence) { prompting = false }
            })
    }
}
