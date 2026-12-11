package `in`.bipul.passman.ui.generator

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import `in`.bipul.passman.R
import `in`.bipul.passman.generator.GeneratorMode
import `in`.bipul.passman.generator.GeneratorOptions
import `in`.bipul.passman.generator.PasswordGenerator
import `in`.bipul.passman.generator.Strength
import `in`.bipul.passman.generator.StrengthMeter
import `in`.bipul.passman.generator.Wordlist
import `in`.bipul.passman.ui.LocalAppState
import `in`.bipul.passman.ui.components.BackTopBar
import `in`.bipul.passman.ui.components.PassIcon
import `in`.bipul.passman.ui.components.StrengthMeterBar
import `in`.bipul.passman.ui.components.colorized
import kotlin.math.roundToInt

/** The generator on its own (from + New); the password editor has it built in too. */
@Composable
fun GeneratorScreen() {
    val app = LocalAppState.current
    Scaffold(
        topBar = { BackTopBar(title = stringResource(R.string.tab_generator), onBack = { app.nav.pop() }) },
        snackbarHost = { SnackbarHost(app.snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            GeneratorPanel(onUse = null)
        }
    }
}

/** The generator: a fresh password or passphrase with every change of its options. [onUse]: offer to use it (in the editor). */
@Composable
fun GeneratorPanel(onUse: ((String) -> Unit)?) {
    val app = LocalAppState.current
    val context = LocalContext.current
    val prefs by app.settings.values.collectAsState()
    val options = prefs.generator
    val words = remember { Wordlist.get(context) }
    var round by remember { mutableIntStateOf(0) }
    val value = remember(options, round) { PasswordGenerator.generate(options, words) }
    val bits = PasswordGenerator.entropyBits(options, words.size)
    val strength = Strength(bits, StrengthMeter.levelOf(bits))
    val label = stringResource(if (options.mode == GeneratorMode.PASSPHRASE) R.string.passphrase else R.string.password)
    fun update(change: (GeneratorOptions) -> GeneratorOptions) = app.settings.update { it.copy(generator = change(it.generator)) }

    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Card(
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(20.dp)) {
                AnimatedContent(targetState = value, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "generated") { v ->
                    Box(Modifier.fillMaxWidth().heightIn(min = 72.dp), contentAlignment = Alignment.CenterStart) {
                        Text(
                            colorized(v),
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium,
                            fontSize = if (v.length > 32) 18.sp else 22.sp,
                            lineHeight = if (v.length > 32) 26.sp else 32.sp,
                        )
                    }
                }
                StrengthMeterBar(strength, Modifier.fillMaxWidth().padding(top = 12.dp))
                Text(
                    stringResource(R.string.entropy_bits, bits.roundToInt()),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { round++ }) {
                        PassIcon(R.drawable.ic_refresh, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.regenerate))
                    }
                    FilledTonalButton(onClick = { app.copy(label, value, secret = true) }) {
                        PassIcon(R.drawable.ic_copy, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.copy))
                    }
                }
            }
        }
        if (onUse != null) {
            Button(onClick = { onUse(value) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (options.mode == GeneratorMode.PASSPHRASE) R.string.use_passphrase else R.string.use_password))
            }
        }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            GeneratorMode.entries.forEachIndexed { i, mode ->
                SegmentedButton(
                    selected = options.mode == mode,
                    onClick = { update { it.copy(mode = mode) } },
                    shape = SegmentedButtonDefaults.itemShape(i, GeneratorMode.entries.size),
                ) { Text(stringResource(if (mode == GeneratorMode.PASSWORD) R.string.password else R.string.passphrase)) }
            }
        }
        Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Column(Modifier.padding(vertical = 8.dp)) {
                if (options.mode == GeneratorMode.PASSWORD) {
                    SliderRow(stringResource(R.string.gen_length), options.length, GeneratorOptions.MIN_LENGTH, GeneratorOptions.MAX_LENGTH) { n -> update { it.copy(length = n) } }
                    // At least one kind of character stays on.
                    val on = listOf(options.upper, options.lower, options.digits, options.symbols).count { it }
                    SwitchRow(stringResource(R.string.gen_upper), options.upper) { v -> if (v || on > 1) update { it.copy(upper = v) } }
                    SwitchRow(stringResource(R.string.gen_lower), options.lower) { v -> if (v || on > 1) update { it.copy(lower = v) } }
                    SwitchRow(stringResource(R.string.gen_digits), options.digits) { v -> if (v || on > 1) update { it.copy(digits = v) } }
                    SwitchRow(stringResource(R.string.gen_symbols), options.symbols) { v -> if (v || on > 1) update { it.copy(symbols = v) } }
                    SwitchRow(stringResource(R.string.gen_ambiguous), options.avoidAmbiguous) { v -> update { it.copy(avoidAmbiguous = v) } }
                } else {
                    SliderRow(stringResource(R.string.gen_words), options.words, GeneratorOptions.MIN_WORDS, GeneratorOptions.MAX_WORDS) { n -> update { it.copy(words = n) } }
                    Text(
                        stringResource(R.string.gen_separator),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(start = 20.dp, top = 8.dp),
                    )
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (sep in GeneratorOptions.SEPARATORS) {
                            FilterChip(
                                selected = options.separator == sep,
                                onClick = { update { it.copy(separator = sep) } },
                                label = {
                                    Text(
                                        when (sep) {
                                            " " -> stringResource(R.string.gen_space)
                                            "" -> stringResource(R.string.gen_none)
                                            else -> sep
                                        },
                                    )
                                },
                            )
                        }
                    }
                    SwitchRow(stringResource(R.string.gen_capitalize), options.capitalize) { v -> update { it.copy(capitalize = v) } }
                    SwitchRow(stringResource(R.string.gen_number), options.includeNumber) { v -> update { it.copy(includeNumber = v) } }
                }
            }
        }
        Text(
            stringResource(if (options.mode == GeneratorMode.PASSPHRASE) R.string.gen_passphrase_note else R.string.gen_password_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Start,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
    }
}

@Composable
private fun SliderRow(label: String, value: Int, min: Int, max: Int, onChange: (Int) -> Unit) {
    Column(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(
                value.toString(),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .padding(horizontal = 10.dp, vertical = 2.dp),
            )
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = min.toFloat()..max.toFloat(),
            steps = max - min - 1,
        )
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
