package `in`.bipul.passman.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import `in`.bipul.passman.R
import `in`.bipul.passman.autofill.Domains
import `in`.bipul.passman.generator.Strength
import `in`.bipul.passman.generator.StrengthLevel
import `in`.bipul.passman.ui.LocalAppState
import `in`.bipul.passman.ui.theme.Depth
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.LoginKind
import kotlinx.coroutines.launch

@Composable
fun PassIcon(@DrawableRes icon: Int, contentDescription: String?, modifier: Modifier = Modifier, tint: Color = Color.Unspecified) {
    if (tint == Color.Unspecified) {
        Icon(painterResource(icon), contentDescription, modifier)
    } else {
        Icon(painterResource(icon), contentDescription, modifier, tint = tint)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackTopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    TopAppBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
            IconButton(onClick = onBack) { PassIcon(R.drawable.ic_arrow_back, stringResource(R.string.cd_back)) }
        },
        actions = { actions() },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
    )
}

/** An item's tile: a glossy gradient square with the site's initial, or the item type's symbol. */
@Composable
fun ItemTile(item: Item, size: Dp = 44.dp) {
    val site = item.login.uris.firstNotNullOfOrNull { Domains.hostOf(it) }?.removePrefix("www.")
    val color = if (item.type == ItemType.LOGIN) Depth.tileColor(site ?: item.name) else Depth.typeColor(item.type)
    val initial = (site ?: item.name).trim().firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()
    Tile(color, size) {
        if (item.type == ItemType.LOGIN && initial != null) {
            Text(initial.toString(), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = (size.value * 0.42f).sp)
        } else {
            PassIcon(typeIcon(item.type), null, Modifier.size(size * 0.5f), tint = Color.White)
        }
    }
}

@Composable
fun Tile(color: Color, size: Dp, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(size * 0.3f)
    Box(
        Modifier
            .size(size)
            .shadow(3.dp, shape, ambientColor = color, spotColor = color)
            .clip(shape)
            .background(Depth.gradient(color)),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxSize().background(Depth.gloss))
        content()
    }
}

fun typeIcon(type: ItemType): Int = when (type) {
    ItemType.LOGIN -> R.drawable.ic_key
    ItemType.NOTE -> R.drawable.ic_note
    ItemType.CARD -> R.drawable.ic_card
    ItemType.IDENTITY -> R.drawable.ic_identity
}

@Composable
fun typeName(type: ItemType): String = stringResource(
    when (type) {
        ItemType.LOGIN -> R.string.type_login
        ItemType.NOTE -> R.string.type_note
        ItemType.CARD -> R.string.type_card
        ItemType.IDENTITY -> R.string.type_identity
    },
)

/** What an item is, as the user knows it: a password, a 2FA code or a passkey for logins, else its type. */
@Composable
fun kindName(type: ItemType, kind: LoginKind): String =
    if (type != ItemType.LOGIN) typeName(type) else stringResource(kindLabel(kind))

fun kindLabel(kind: LoginKind): Int = when (kind) {
    LoginKind.PASSWORD -> R.string.kind_password
    LoginKind.TOTP -> R.string.kind_totp
    LoginKind.PASSKEY -> R.string.kind_passkey
}

fun kindIcon(kind: LoginKind): Int = when (kind) {
    LoginKind.PASSWORD -> R.drawable.ic_password
    LoginKind.TOTP -> R.drawable.ic_timer
    LoginKind.PASSKEY -> R.drawable.ic_passkey
}

/** A rounded card holding a group of fields. */
@Composable
fun FieldCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(vertical = 6.dp), content = content)
    }
}

/**
 * One field on an item's page: its label above its value, with a copy button. A [secret] value
 * shows as dots until revealed.
 */
@Composable
fun FieldRow(
    label: String,
    value: String,
    secret: Boolean = false,
    monospace: Boolean = false,
    copyLabel: String = label,
    leading: (@Composable () -> Unit)? = null,
    extra: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    if (value.isEmpty()) return
    val app = LocalAppState.current
    var shown by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .let { if (onClick != null) it.selectable(selected = false, onClick = onClick, role = Role.Button) else it }
            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(2.dp))
            when {
                secret && !shown -> Text("••••••••••", style = MaterialTheme.typography.bodyLarge, letterSpacing = 2.sp)
                secret || monospace -> Text(colorized(value), style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace)
                else -> Text(value, style = MaterialTheme.typography.bodyLarge)
            }
            extra?.invoke()
        }
        if (secret) {
            IconButton(onClick = { shown = !shown }) {
                PassIcon(
                    if (shown) R.drawable.ic_visibility_off else R.drawable.ic_visibility,
                    stringResource(if (shown) R.string.cd_hide else R.string.cd_show),
                )
            }
        }
        IconButton(onClick = { app.copy(copyLabel, value, secret) }) {
            PassIcon(R.drawable.ic_copy, stringResource(R.string.cd_copy, label))
        }
    }
}

/** A password with its digits and symbols coloured, so look-alike characters are easy to tell apart. */
@Composable
fun colorized(text: String): AnnotatedString = buildAnnotatedString {
    for (c in text) {
        when {
            c.isDigit() -> withStyle(SpanStyle(color = Depth.Digit)) { append(c) }
            !c.isLetterOrDigit() -> withStyle(SpanStyle(color = Depth.Symbol)) { append(c) }
            else -> append(c)
        }
    }
}

/** Five bars and a word for how strong a password is. */
@Composable
fun StrengthMeterBar(strength: Strength, modifier: Modifier = Modifier) {
    val color = Depth.strength(strength.level)
    Column(modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (i in 0..4) {
                Box(
                    Modifier
                        .weight(1f)
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(if (i <= strength.level.ordinal) color else MaterialTheme.colorScheme.surfaceVariant),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            strengthLabel(strength),
            style = MaterialTheme.typography.labelMedium,
            color = color,
        )
    }
}

@Composable
fun strengthLabel(strength: Strength): String {
    if (strength.common) return stringResource(R.string.strength_common)
    return stringResource(
        when (strength.level) {
            StrengthLevel.VERY_WEAK -> R.string.strength_very_weak
            StrengthLevel.WEAK -> R.string.strength_weak
            StrengthLevel.FAIR -> R.string.strength_fair
            StrengthLevel.STRONG -> R.string.strength_strong
            StrengthLevel.VERY_STRONG -> R.string.strength_very_strong
        },
    )
}

/** A password field: dots until revealed, and a keyboard that doesn't learn or suggest. */
@Composable
fun PasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    supportingText: String? = null,
    imeAction: ImeAction = ImeAction.Done,
    onDone: () -> Unit = {},
    trailingExtra: (@Composable () -> Unit)? = null,
) {
    var shown by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        isError = isError,
        supportingText = supportingText?.let { { Text(it) } },
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
            imeAction = imeAction,
        ),
        keyboardActions = KeyboardActions(onDone = { onDone() }, onGo = { onDone() }, onNext = { onDone() }),
        trailingIcon = {
            Row {
                trailingExtra?.invoke()
                IconButton(onClick = { shown = !shown }) {
                    PassIcon(
                        if (shown) R.drawable.ic_visibility_off else R.drawable.ic_visibility,
                        stringResource(if (shown) R.string.cd_hide else R.string.cd_show),
                    )
                }
            }
        },
    )
}

@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    danger: Boolean = false,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(confirm, color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Asks for the master password again (before exports and other sensitive steps); [onConfirmed] once it's right. */
@Composable
fun MasterPasswordDialog(title: String, text: String, confirm: String, onConfirmed: () -> Unit, onDismiss: () -> Unit) {
    val app = LocalAppState.current
    var password by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val submit = {
        if (password.isNotEmpty() && !checking) {
            checking = true
            scope.launch {
                val ok = app.vault.checkPassword(password)
                checking = false
                if (ok) {
                    password = ""
                    onConfirmed()
                } else {
                    wrong = true
                }
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!checking) onDismiss() },
        title = { Text(title) },
        text = {
            Column {
                Text(text)
                Spacer(Modifier.height(16.dp))
                PasswordField(
                    value = password,
                    onValueChange = {
                        password = it
                        wrong = false
                    },
                    label = stringResource(R.string.master_password),
                    isError = wrong,
                    supportingText = if (wrong) stringResource(R.string.wrong_password) else null,
                    onDone = { submit() },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { submit() }, enabled = password.isNotEmpty() && !checking) {
                if (checking) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(confirm)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !checking) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Picks one of [options] (settings like the auto-lock time). */
@Composable
fun <T> ChoiceDialog(title: String, options: List<T>, selected: T, label: @Composable (T) -> String, onSelect: (T) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (option in options) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .selectable(selected = option == selected, onClick = { onSelect(option) }, role = Role.RadioButton)
                            .padding(vertical = 10.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = option == selected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(label(option), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

/** A big tile, a title and a line of text, for empty lists and welcome screens. */
@Composable
fun EmptyState(@DrawableRes icon: Int, title: String, text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary, actions: @Composable ColumnScope.() -> Unit = {}) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Tile(color, 88.dp) { PassIcon(icon, null, Modifier.size(44.dp), tint = Color.White) }
        Spacer(Modifier.height(20.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Spacer(Modifier.height(20.dp))
        actions()
    }
}

/** A dimmed, blocking progress dialog while something slow runs (deriving the key, reading a file). */
@Composable
fun BusyDialog(text: String) {
    AlertDialog(
        onDismissRequest = {},
        confirmButton = {},
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(28.dp))
                Spacer(Modifier.width(20.dp))
                Text(text, style = MaterialTheme.typography.bodyLarge)
            }
        },
    )
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

/** A bottom-bar tab's title, with the lock button. */
@Composable
fun TabHeader(title: String) {
    val app = LocalAppState.current
    Row(
        Modifier.statusBarsPadding().padding(start = 20.dp, end = 8.dp, top = 16.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
        IconButton(onClick = { app.vault.lock() }) { PassIcon(R.drawable.ic_lock, stringResource(R.string.lock_now)) }
    }
}

/** A rounded search box. */
@Composable
fun SearchPill(query: String, onQuery: (String) -> Unit, hint: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(48.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            PassIcon(R.drawable.ic_search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(12.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(hint, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQuery,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQuery("") }) { PassIcon(R.drawable.ic_close, stringResource(R.string.cd_clear_search)) }
            }
        }
    }
}
