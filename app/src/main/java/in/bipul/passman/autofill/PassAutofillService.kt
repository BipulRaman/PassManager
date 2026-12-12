package `in`.bipul.passman.autofill

import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.content.Intent
import android.os.Build
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.SaveCallback
import android.service.autofill.SaveRequest
import android.view.View
import android.view.autofill.AutofillId
import `in`.bipul.passman.passApp
import java.util.concurrent.atomic.AtomicInteger

/**
 * PassManager as Android's autofill service: it offers the vault's logins on sign-in forms in apps
 * and browsers, and offers to save the ones typed there. Nothing leaves the phone: matching happens
 * here, against the vault in memory, and only once it's unlocked.
 */
class PassAutofillService : AutofillService() {

    override fun onFillRequest(request: FillRequest, cancellationSignal: CancellationSignal, callback: FillCallback) {
        val structure = request.fillContexts.lastOrNull()?.structure
        val packageName = structure?.activityComponent?.packageName
        if (structure == null || packageName == null || packageName == this.packageName) {
            callback.onSuccess(null)
            return
        }
        val form = Scanner.form(structure)
        if (form == null) {
            callback.onSuccess(null)
            return
        }
        val target = FillTarget.of(packageName, form.all.firstNotNullOfOrNull { it.webDomain }, TrustedBrowsers.isTrusted(this, packageName))
        val app = passApp
        app.autoLock.lockIfDue()
        callback.onSuccess(Responses.fill(this, app, form, target))
    }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
        val structures = request.fillContexts.map { it.structure }
        val packageName = structures.lastOrNull()?.activityComponent?.packageName
        if (packageName == null || packageName == this.packageName || !passApp.settings.current.offerToSave) {
            callback.onSuccess()
            return
        }
        // A two-step sign-in has the username on an earlier screen than the password.
        val forms = structures.mapNotNull { Scanner.form(it, forSave = true) }
        val password = forms.asReversed().firstNotNullOfOrNull { it.typedPassword }
        val username = forms.firstNotNullOfOrNull { it.typedUsername }.orEmpty()
        if (password.isNullOrEmpty()) {
            callback.onSuccess()
            return
        }
        val webDomain = forms.asReversed().firstNotNullOfOrNull { f -> f.all.firstNotNullOfOrNull { it.webDomain } }
        val target = FillTarget.of(packageName, webDomain, TrustedBrowsers.isTrusted(this, packageName))
        val intent = AutofillActivity.saveIntent(this, target, username, password)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            callback.onSuccess(pendingIntent(intent).intentSender)
        } else {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            callback.onSuccess()
        }
    }

    private fun pendingIntent(intent: Intent): PendingIntent =
        PendingIntent.getActivity(this, nextRequestCode(), intent, PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    companion object {
        private val requestCodes = AtomicInteger(1)

        fun nextRequestCode(): Int = requestCodes.getAndIncrement()
    }
}

/** Reads the fields of a screen out of the assist structure Android hands to autofill services. */
internal object Scanner {

    /** The login form on [structure], if there's one. Only fields of one website take part. */
    fun form(structure: AssistStructure, forSave: Boolean = false): LoginForm<AutofillId>? {
        val fields = mutableListOf<FormField<AutofillId>>()
        for (i in 0 until structure.windowNodeCount) visit(structure.getWindowNodeAt(i).rootViewNode, null, fields)
        val all = FormParser.parse(fields)
        if (all.isEmpty) return null
        // A sign-in frame from another website, embedded in a page, keeps its own fields: fill (and save)
        // only the fields of the site the user is on (where the focus is, else the password's).
        val anchor = all.all.firstOrNull { it.focused } ?: all.passwords.firstOrNull() ?: all.newPasswords.firstOrNull() ?: all.usernames.first()
        val form = if (fields.all { it.webDomain == anchor.webDomain }) all else FormParser.parse(fields.filter { it.webDomain == anchor.webDomain })
        if (form.isEmpty) return null
        // A username alone (the first step of a two-step sign-in) is worth offering logins for, but not saving.
        if (forSave && form.passwords.isEmpty() && form.newPasswords.isEmpty()) return form.takeIf { it.typedUsername != null }
        return form
    }

    private fun visit(node: AssistStructure.ViewNode, inheritedDomain: String?, out: MutableList<FormField<AutofillId>>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val important = node.importantForAutofill
            if (important == View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS || important == View.IMPORTANT_FOR_AUTOFILL_YES_EXCLUDE_DESCENDANTS) {
                if (important == View.IMPORTANT_FOR_AUTOFILL_YES_EXCLUDE_DESCENDANTS) add(node, inheritedDomain, out)
                return
            }
            if (important == View.IMPORTANT_FOR_AUTOFILL_NO) {
                children(node, inheritedDomain, out)
                return
            }
        }
        add(node, inheritedDomain, out)
        children(node, inheritedDomain, out)
    }

    private fun children(node: AssistStructure.ViewNode, inheritedDomain: String?, out: MutableList<FormField<AutofillId>>) {
        val domain = webDomainOf(node) ?: inheritedDomain
        for (i in 0 until node.childCount) visit(node.getChildAt(i), domain, out)
    }

    private fun add(node: AssistStructure.ViewNode, inheritedDomain: String?, out: MutableList<FormField<AutofillId>>) {
        val id = node.autofillId ?: return
        if (node.autofillType != View.AUTOFILL_TYPE_TEXT) return
        val html = node.htmlInfo
        out += FormField(
            key = id,
            hints = node.autofillHints?.toList().orEmpty(),
            inputType = node.inputType,
            htmlTag = html?.tag?.lowercase(),
            htmlAttributes = html?.attributes?.associate { it.first.lowercase() to it.second.orEmpty() }.orEmpty(),
            idEntry = node.idEntry,
            hint = node.hint,
            visible = node.visibility == View.VISIBLE,
            focused = node.isFocused,
            value = node.autofillValue?.takeIf { it.isText }?.textValue?.toString(),
            webDomain = webDomainOf(node) ?: inheritedDomain,
        )
    }

    private fun webDomainOf(node: AssistStructure.ViewNode): String? =
        node.webDomain?.trim()?.trimEnd('.')?.lowercase()?.takeIf { it.isNotEmpty() }?.let(Domains::toAscii)
}

/** Browsers: apps whose logins belong to the website shown, never to the app itself. */
internal object Browsers {
    val PACKAGES = setOf(
        "com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.chrome.canary", "org.chromium.chrome", "com.google.android.apps.chrome",
        "org.mozilla.firefox", "org.mozilla.firefox_beta", "org.mozilla.fenix", "org.mozilla.focus", "org.mozilla.klar", "org.mozilla.fennec_fdroid",
        "org.mozilla.reference.browser", "io.github.forkmaintainers.iceraven", "org.ironfoxoss.ironfox", "us.spotco.fennec_dos",
        "com.microsoft.emmx", "com.microsoft.emmx.beta", "com.microsoft.emmx.dev", "com.microsoft.emmx.canary",
        "com.brave.browser", "com.brave.browser_beta", "com.brave.browser_nightly", "com.opera.browser", "com.opera.browser.beta",
        "com.opera.mini.native", "com.opera.gx", "com.opera.touch", "com.sec.android.app.sbrowser", "com.sec.android.app.sbrowser.beta",
        "com.duckduckgo.mobile.android", "com.vivaldi.browser", "com.vivaldi.browser.snapshot", "com.kiwibrowser.browser",
        "com.yandex.browser", "com.UCMobile.intl", "com.uc.browser.en", "mark.via.gp", "org.bromite.bromite", "org.cromite.cromite",
        "com.ecosia.android", "app.vanadium.browser", "com.mi.globalbrowser", "com.huawei.browser", "com.android.browser",
        "org.torproject.torbrowser", "acr.browser.lightning", "com.naver.whale", "com.stoutner.privacybrowser.standard",
        "com.ghostery.android.ghostery", "com.qwant.liberty", "jp.hazuki.yuzubrowser", "com.cloudmosa.puffinFree",
    )
}
