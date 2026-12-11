package `in`.bipul.passman.autofill

import android.app.PendingIntent
import android.content.Context
import android.content.IntentSender
import android.content.res.Configuration
import android.os.Build
import android.service.autofill.Dataset
import android.service.autofill.Field
import android.service.autofill.FillResponse
import android.service.autofill.Presentations
import android.service.autofill.SaveInfo
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import `in`.bipul.passman.PassManagerApp
import `in`.bipul.passman.R
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.VaultState

/** The suggestions autofill shows under a sign-in field. */
internal object Responses {
    private const val MAX_SUGGESTIONS = 8

    fun fill(context: Context, app: PassManagerApp, form: LoginForm<AutofillId>, target: FillTarget): FillResponse {
        val builder = FillResponse.Builder()
        val open = (app.vault.current as? VaultState.Open)?.takeIf { app.vault.isUnlocked }
        val matcher = LoginMatcher(PublicSuffixes.get(context))
        if (open != null) {
            for (item in matcher.matches(open.active, target).take(MAX_SUGGESTIONS)) dataset(context, form, item)?.let(builder::addDataset)
            builder.addDataset(pickDataset(context, form, target, locked = false))
        } else {
            builder.addDataset(pickDataset(context, form, target, locked = true))
        }
        val saveable = form.passwords.isNotEmpty() || form.newPasswords.isNotEmpty()
        val never = open != null && matcher.neverSave(open.contents.neverSave, target)
        if (app.settings.current.offerToSave && saveable && !never) builder.setSaveInfo(saveInfo(form))
        return builder.build()
    }

    /** [item]'s username and password, for the fields of [form]; null if it has neither. */
    fun dataset(context: Context, form: LoginForm<AutofillId>, item: Item): Dataset? {
        val subtitle = item.login.username.ifEmpty { context.getString(R.string.autofill_no_username) }
        val builder = DatasetBuilder(AutofillViews.row(context, item.name, subtitle, R.drawable.ic_key))
        var values = 0
        if (item.login.username.isNotEmpty()) {
            for (f in form.usernames) {
                builder.value(f.key, AutofillValue.forText(item.login.username))
                values++
            }
        }
        if (item.login.password.isNotEmpty()) {
            for (f in form.passwords.ifEmpty { form.newPasswords }) {
                builder.value(f.key, AutofillValue.forText(item.login.password))
                values++
            }
        }
        return if (values == 0) null else builder.build()
    }

    /** "Unlock PassManager" or "Search PassManager": opens PassManager to pick a login, then fills it. */
    private fun pickDataset(context: Context, form: LoginForm<AutofillId>, target: FillTarget, locked: Boolean): Dataset {
        val row = if (locked) {
            AutofillViews.row(context, context.getString(R.string.autofill_unlock), context.getString(R.string.autofill_unlock_subtitle), R.drawable.ic_lock)
        } else {
            AutofillViews.row(context, context.getString(R.string.autofill_search), context.getString(R.string.autofill_search_subtitle), R.drawable.ic_search)
        }
        val intent = AutofillActivity.pickIntent(context, target, form.usernames.map { it.key }, form.passwords.ifEmpty { form.newPasswords }.map { it.key }, fromLocked = locked)
        val sender = PendingIntent.getActivity(
            context,
            PassAutofillService.nextRequestCode(),
            intent,
            PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        ).intentSender
        val builder = DatasetBuilder(row)
        for (f in form.all) builder.value(f.key, null)
        builder.authentication(sender)
        return builder.build()
    }

    private fun saveInfo(form: LoginForm<AutofillId>): SaveInfo {
        val required = form.newPasswords.ifEmpty { form.passwords }.map { it.key }
        val optional = form.usernames.map { it.key } + if (form.newPasswords.isNotEmpty()) form.passwords.map { it.key } else emptyList()
        var type = SaveInfo.SAVE_DATA_TYPE_PASSWORD
        if (form.usernames.isNotEmpty()) type = type or SaveInfo.SAVE_DATA_TYPE_USERNAME
        val builder = SaveInfo.Builder(type, required.toTypedArray())
        if (optional.isNotEmpty()) builder.setOptionalIds(optional.toTypedArray())
        // Single-page sign-ins (and web pages) don't close a screen: save when the form disappears.
        builder.setFlags(SaveInfo.FLAG_SAVE_ON_ALL_VIEWS_INVISIBLE)
        return builder.build()
    }
}

/** Dataset.Builder across Android versions (Android 13 replaced the presentation and value calls). */
internal class DatasetBuilder(presentation: RemoteViews) {
    @Suppress("DEPRECATION")
    private val builder: Dataset.Builder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Dataset.Builder(Presentations.Builder().setMenuPresentation(presentation).build())
        } else {
            Dataset.Builder(presentation)
        }

    /** [value] null: filled once the dataset's authentication returns the real one. */
    @Suppress("DEPRECATION")
    fun value(id: AutofillId, value: AutofillValue?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            builder.setField(id, if (value == null) null else Field.Builder().setValue(value).build())
        } else {
            builder.setValue(id, value)
        }
    }

    fun authentication(sender: IntentSender) {
        builder.setAuthentication(sender)
    }

    fun build(): Dataset = builder.build()
}

/** The rows of autofill's suggestion list, drawn by the app being filled (RemoteViews). */
internal object AutofillViews {
    fun row(context: Context, title: String, subtitle: String, icon: Int): RemoteViews {
        val dark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        return RemoteViews(context.packageName, R.layout.autofill_item).apply {
            setTextViewText(R.id.autofill_title, title)
            setTextViewText(R.id.autofill_subtitle, subtitle)
            setImageViewResource(R.id.autofill_icon, icon)
            setInt(R.id.autofill_root, "setBackgroundColor", if (dark) 0xFF1F1F25.toInt() else 0xFFFFFFFF.toInt())
            setTextColor(R.id.autofill_title, if (dark) 0xFFE4E1E9.toInt() else 0xFF1B1B21.toInt())
            setTextColor(R.id.autofill_subtitle, if (dark) 0xFFC6C5D0.toInt() else 0xFF46464F.toInt())
            setInt(R.id.autofill_icon, "setColorFilter", if (dark) 0xFFBAC3FF.toInt() else 0xFF4355B9.toInt())
        }
    }
}
