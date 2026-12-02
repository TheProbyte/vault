package com.theprobyte.vault

import android.app.PendingIntent
import android.content.Context
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.CreateCredentialUnknownException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.provider.AuthenticationAction
import androidx.credentials.provider.BeginCreateCredentialRequest
import androidx.credentials.provider.BeginCreateCredentialResponse
import androidx.credentials.provider.BeginCreatePublicKeyCredentialRequest
import androidx.credentials.provider.BeginGetCredentialRequest
import androidx.credentials.provider.BeginGetCredentialResponse
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import androidx.credentials.provider.CreateEntry
import androidx.credentials.provider.CredentialProviderService
import androidx.credentials.provider.ProviderClearCredentialStateRequest
import androidx.credentials.provider.PublicKeyCredentialEntry
import org.json.JSONObject

/**
 * Vault as a passkey provider (Android 14 and up). Like autofill, this part never opens the vault:
 * it lists which passkeys fit the site from the sealed index (site and account names only), and each
 * offer carries an unlock step. Signing happens in FillActivity, after your fingerprint or password.
 */
class PasskeyService : CredentialProviderService() {

    override fun onBeginCreateCredentialRequest(
        request: BeginCreateCredentialRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginCreateCredentialResponse, CreateCredentialException>,
    ) {
        if (request !is BeginCreatePublicKeyCredentialRequest) {
            callback.onError(CreateCredentialUnknownException("Vault keeps passkeys here; passwords go through autofill"))
            return
        }
        val pi = pending(this, FillActivity.passkeyIntent(this, FillActivity.MODE_PK_CREATE, null, null))
        callback.onResult(BeginCreateCredentialResponse.Builder()
            .addCreateEntry(CreateEntry.Builder("Vault", pi).setDescription("Kept in your vault, and in its backups").build())
            .build())
    }

    override fun onBeginGetCredentialRequest(
        request: BeginGetCredentialRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginGetCredentialResponse, GetCredentialException>,
    ) {
        Session.checkExpiry(this)
        callback.onResult(offers(this, request))
    }

    override fun onClearCredentialStateRequest(
        request: ProviderClearCredentialStateRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<Void?, ClearCredentialException>,
    ) {
        callback.onResult(null)
    }

    companion object {
        fun pending(ctx: Context, i: android.content.Intent): PendingIntent =
            PendingIntent.getActivity(ctx, VaultAutofillService.nextCode(), i, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        /** The ids a site said it will accept, written the way Vault stores them. */
        fun allowed(json: JSONObject): Set<String> {
            val a = json.optJSONArray("allowCredentials") ?: return emptySet()
            return (0 until a.length()).mapNotNull { i ->
                try { WebAuthn.idText(WebAuthn.unb64(a.getJSONObject(i).getString("id"))) } catch (e: Exception) { null }
            }.toSet()
        }

        /** Every passkey Vault has for the site asking (or "Unlock Vault", when sites are hidden while locked). */
        fun offers(ctx: Context, request: BeginGetCredentialRequest): BeginGetCredentialResponse {
            val b = BeginGetCredentialResponse.Builder()
            val hidden = !Session.unlocked && VaultApp.prefs(ctx).hideSitesWhenLocked
            if (hidden) {
                b.addAuthenticationAction(AuthenticationAction("Unlock Vault", pending(ctx, FillActivity.passkeyIntent(ctx, FillActivity.MODE_PK_UNLOCK, null, null))))
                return b.build()
            }
            val index = Session.readIndex(ctx)
            for (opt in request.beginGetCredentialOptions) {
                if (opt !is BeginGetPublicKeyCredentialOption) continue
                val json = try { JSONObject(opt.requestJson) } catch (e: Exception) { continue }
                val rpId = json.optString("rpId")
                val allow = allowed(json)
                for (e in index) for (p in e.passkeys) {
                    if (!p.rpId.equals(rpId, true)) continue
                    if (allow.isNotEmpty() && WebAuthn.idText(WebAuthn.idBytes(p.credentialId)) !in allow) continue
                    val pi = pending(ctx, FillActivity.passkeyIntent(ctx, FillActivity.MODE_PK_GET, e.id, p.credentialId))
                    b.addCredentialEntry(PublicKeyCredentialEntry.Builder(ctx, p.user.ifEmpty { e.name }, pi, opt)
                        .setDisplayName(e.name).build())
                }
            }
            return b.build()
        }
    }
}
