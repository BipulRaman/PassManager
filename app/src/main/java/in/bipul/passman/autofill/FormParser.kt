package `in`.bipul.passman.autofill

import android.text.InputType

/** One field of a screen or web page, as autofill describes it. [key] identifies it (an AutofillId). */
data class FormField<K>(
    val key: K,
    val hints: List<String> = emptyList(),
    val inputType: Int = 0,
    val htmlTag: String? = null,
    /** HTML attributes, names in lower case (type, name, id, autocomplete, placeholder…). */
    val htmlAttributes: Map<String, String> = emptyMap(),
    val idEntry: String? = null,
    val hint: String? = null,
    val isText: Boolean = true,
    val visible: Boolean = true,
    val focused: Boolean = false,
    /** What's typed in it (for saving). */
    val value: String? = null,
    /** The website it's part of (fields of an embedded frame from another site report that site). */
    val webDomain: String? = null,
)

/** The login fields of a form; [newPassword] when it sets a password (sign-up, change password). */
data class LoginForm<K>(
    val usernames: List<FormField<K>>,
    val passwords: List<FormField<K>>,
    val newPasswords: List<FormField<K>>,
) {
    val isEmpty: Boolean get() = usernames.isEmpty() && passwords.isEmpty() && newPasswords.isEmpty()
    val all: List<FormField<K>> get() = usernames + passwords + newPasswords

    /** The password typed, for saving: a new one if the form sets one, else the current one. */
    val typedPassword: String? get() =
        newPasswords.firstNotNullOfOrNull { it.value?.takeIf(String::isNotEmpty) }
            ?: passwords.lastOrNull { !it.value.isNullOrEmpty() }?.value

    val typedUsername: String? get() = usernames.firstNotNullOfOrNull { it.value?.trim()?.takeIf(String::isNotEmpty) }
}

/**
 * Finds the username and password fields of a form, the way the page or app describes them: autofill
 * hints first, then HTML attributes (type, autocomplete), Android input types, and last the field's
 * name and hint text. A form without a password field counts only if its username field is clearly
 * one (the first step of a two-step sign-in).
 */
object FormParser {
    private enum class Role { USERNAME, USERNAME_GUESS, PASSWORD, NEW_PASSWORD, OTHER, IGNORE }

    fun <K> parse(fields: List<FormField<K>>): LoginForm<K> {
        val roles = fields.map { it to roleOf(it) }
        val passwords = roles.filter { it.second == Role.PASSWORD }.map { it.first }
        val newPasswords = roles.filter { it.second == Role.NEW_PASSWORD }.map { it.first }
        val anyPassword = passwords.isNotEmpty() || newPasswords.isNotEmpty()
        var usernames = roles.filter { it.second == Role.USERNAME || (anyPassword && it.second == Role.USERNAME_GUESS) }.map { it.first }
        if (anyPassword && usernames.isEmpty()) {
            // The usual layout: the username is the text field just before the password.
            val firstPassword = roles.indexOfFirst { it.second == Role.PASSWORD || it.second == Role.NEW_PASSWORD }
            roles.subList(0, firstPassword).lastOrNull { it.second == Role.OTHER && isPlainText(it.first) }?.let { usernames = listOf(it.first) }
        }
        return LoginForm(usernames, passwords, newPasswords)
    }

    private fun <K> roleOf(f: FormField<K>): Role {
        if (!f.isText || !f.visible) return Role.IGNORE
        for (raw in f.hints) {
            when (raw.lowercase().replace("-", "").replace("_", "")) {
                "password", "currentpassword" -> return Role.PASSWORD
                "newpassword" -> return Role.NEW_PASSWORD
                "username", "emailaddress", "email", "newusername" -> return Role.USERNAME
                "off", "on" -> Unit
                else -> return Role.OTHER
            }
        }
        val html = f.htmlAttributes
        if (f.htmlTag != null) {
            val type = html["type"]?.lowercase().orEmpty()
            val autocomplete = html["autocomplete"]?.lowercase().orEmpty()
            when {
                type in IGNORED_HTML_TYPES -> return Role.IGNORE
                "new-password" in autocomplete -> return if (type == "password" || type.isEmpty()) Role.NEW_PASSWORD else Role.OTHER
                type == "password" || "current-password" in autocomplete -> return Role.PASSWORD
                "one-time-code" in autocomplete -> return Role.OTHER
                "username" in autocomplete || autocomplete.split(' ').contains("email") || type == "email" -> return Role.USERNAME
            }
        }
        val inputClass = f.inputType and InputType.TYPE_MASK_CLASS
        val variation = f.inputType and InputType.TYPE_MASK_VARIATION
        if (inputClass == InputType.TYPE_CLASS_TEXT) {
            when (variation) {
                InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD -> return Role.PASSWORD
                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> return Role.USERNAME
            }
        }
        if (inputClass == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return Role.PASSWORD
        val words = listOfNotNull(f.idEntry, f.hint, html["name"], html["id"], html["placeholder"], html["aria-label"])
            .joinToString(" ").lowercase()
        if (words.isEmpty()) return Role.OTHER
        if (PASSWORD_WORDS.any { it in words } && "one-time" !in words) return Role.PASSWORD
        if (USERNAME_WORDS.any { it in words }) return Role.USERNAME_GUESS
        if (EXCLUDED.any { it in words }) return Role.OTHER
        if (MAYBE_USERNAME_WORDS.any { it in words }) return Role.USERNAME_GUESS
        return Role.OTHER
    }

    /** A one-line text field (not a number, date or multi-line one): what a username field looks like. */
    private fun <K> isPlainText(f: FormField<K>): Boolean {
        if (f.htmlTag != null) return (f.htmlAttributes["type"]?.lowercase() ?: "text") in setOf("text", "tel", "")
        val inputClass = f.inputType and InputType.TYPE_MASK_CLASS
        return f.inputType == 0 || inputClass == InputType.TYPE_CLASS_TEXT && (f.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0 ||
            inputClass == InputType.TYPE_CLASS_PHONE
    }

    private val IGNORED_HTML_TYPES = setOf("hidden", "submit", "button", "checkbox", "radio", "search", "file", "image", "reset", "date", "color", "range")
    private val PASSWORD_WORDS = listOf("password", "passwd", "passcode", "pwd", "kennwort", "contraseña", "senha", "mot de passe", "パスワード")

    /** Clearly a username field, even when "address" or the like is in its label ("Email address"). */
    private val USERNAME_WORDS = listOf("username", "user name", "userid", "user_id", "login", "email", "e-mail")
    private val MAYBE_USERNAME_WORDS = listOf("account", "identifier", "uname", "user", "mobile", "phone")
    private val EXCLUDED = listOf("search", "captcha", "otp", "one-time", "verification", "coupon", "promo", "card", "cvv", "cvc", "zip", "postal", "address", "city", "first", "last")
}
