package app.gumpaper.app.backup

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import app.gumpaper.store.backup.BackupException
import app.gumpaper.store.backup.DriveTokens
import app.gumpaper.store.backup.Problem
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** `drive.file`: GumPaper can see and change only the files it made itself, never the rest of the Drive (PRIV-01). */
private fun request(email: String) = AuthorizationRequest.builder()
    .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive.file")))
    .setAccount(Account(email, "com.google"))
    .build()

private fun problemOf(e: Throwable): BackupException {
    val api = e as? ApiException ?: return BackupException(Problem.BUSY, "Google sign-in did not answer", e)
    val p = when (api.statusCode) {
        CommonStatusCodes.NETWORK_ERROR, CommonStatusCodes.TIMEOUT -> Problem.OFFLINE
        CommonStatusCodes.SIGN_IN_REQUIRED, CommonStatusCodes.INVALID_ACCOUNT, CommonStatusCodes.RESOLUTION_REQUIRED, CommonStatusCodes.CANCELED -> Problem.SIGN_IN
        CommonStatusCodes.DEVELOPER_ERROR, CommonStatusCodes.API_NOT_CONNECTED -> Problem.SETUP
        else -> if ("UNREGISTERED" in (api.message ?: "")) Problem.SETUP else Problem.BUSY
    }
    return BackupException(p, "Google sign-in answered ${api.statusCode}: ${api.message}", e)
}

/** Tokens from Google Play services, which keeps the sign-in itself: GumPaper stores no password or token. */
class GoogleTokens(private val context: Context, private val email: () -> String?) : DriveTokens {
    override fun token(): String {
        val who = email() ?: throw BackupException(Problem.SIGN_IN, "not connected")
        val r = wait { Identity.getAuthorizationClient(context).authorize(request(who)) }
        // Something to agree to first can only be shown by a screen: BACKUP-05 says so on the backup card.
        if (r.hasResolution()) throw BackupException(Problem.SIGN_IN, "Google asks for agreement again")
        return r.accessToken ?: throw BackupException(Problem.SIGN_IN, "Google gave no token")
    }

    override fun forget(token: String) {
        try { wait { Identity.getAuthorizationClient(context).clearToken(ClearTokenRequest.builder().setToken(token).build()) } } catch (e: BackupException) { Log.w("GumPaper", "an old Drive token was not cleared", e) }
    }

    private fun <T> wait(task: () -> com.google.android.gms.tasks.Task<T>): T = try { Tasks.await(task(), 30, TimeUnit.SECONDS) } catch (e: ExecutionException) { throw problemOf(e.cause ?: e) } catch (e: TimeoutException) { throw BackupException(Problem.OFFLINE, "Google sign-in took too long", e) }
}

/**
 * Connecting Google Drive from a screen: Android's own list of the tablet's Google accounts, then
 * Google's question whether GumPaper may keep files there (only asked the first time).
 */
class DriveSignIn(private val activity: Activity, private val accountCode: Int, private val consentCode: Int, private val backups: Backups) {
    private var email: String? = null
    /** Told how it ended: null when connected, or what went wrong; not called when the owner backed out. */
    var onEnd: (Problem?) -> Unit = {}

    @Suppress("DEPRECATION")
    fun start() {
        val again = backups.email
        if (again != null) ask(again)
        else activity.startActivityForResult(AccountManager.newChooseAccountIntent(null, null, arrayOf("com.google"), null, null, null, null), accountCode)
    }

    fun answered(account: Boolean, ok: Boolean, data: Intent?) {
        if (account) { if (ok) data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)?.let(::ask); return }
        try {
            val r = Identity.getAuthorizationClient(activity).getAuthorizationResultFromIntent(data)
            if (r.accessToken != null) done() else onEnd(Problem.SIGN_IN)
        } catch (e: ApiException) {
            Log.w("GumPaper", "Google Drive was not connected", e)
            // Closing Google's question is an answer too, not a fault.
            if (e.statusCode != CommonStatusCodes.CANCELED) onEnd(problemOf(e).problem)
        }
    }

    @Suppress("DEPRECATION")
    private fun ask(who: String) {
        email = who
        Identity.getAuthorizationClient(activity).authorize(request(who))
            .addOnSuccessListener(activity) { r ->
                val question = r.pendingIntent
                if (r.hasResolution() && question != null) activity.startIntentSenderForResult(question.intentSender, consentCode, null, 0, 0, 0)
                else done()
            }
            .addOnFailureListener(activity) { e -> Log.w("GumPaper", "Google Drive was not connected", e); onEnd(problemOf(e).problem) }
    }

    private fun done() { backups.connect(email ?: return); onEnd(null) }
}
