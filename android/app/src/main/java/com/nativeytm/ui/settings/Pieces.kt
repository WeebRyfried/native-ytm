package com.nativeytm.ui.settings

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.nativeytm.R
import com.nativeytm.ui.Switch
import com.nativeytm.ui.look
import com.nativeytm.ui.medium
import com.nativeytm.ui.regular
import com.nativeytm.ui.semibold
import kotlin.math.roundToInt

// What Settings' cards are made of (src/ui/settings.rs, "Pieces").

/** The room between a card's edge and what it holds. */
internal val INSET = 20.dp

/** A titled card of rows. */
@Composable
internal fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Text(title, Modifier.padding(top = 26.dp, bottom = 8.dp).semantics { heading() }, style = semibold(15.0), color = look.textDim)
    CardBody(content)
}

@Composable
internal fun CardBody(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(look.surface).padding(vertical = 4.dp), content = content)

/** A heading that opens and closes what follows. */
@Composable
internal fun Expander(title: String, open: Boolean, onToggle: () -> Unit) = Row(
    Modifier.padding(top = 14.dp).fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onToggle)
        .semantics { heading(); stateDescription = if (open) "Open" else "Closed" },
    horizontalArrangement = Arrangement.spacedBy(6.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(title, style = semibold(15.0), color = look.textDim)
    Icon(painterResource(if (open) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down), null, Modifier.size(16.dp), tint = look.textDim)
}

/**
 * One setting: its name and a line on what it does on the left, its control
 * on the right, or beneath them where that leaves too little room to read.
 */
@Composable
internal fun Setting(title: String, detail: String = "", modifier: Modifier = Modifier, control: @Composable () -> Unit = {}) = Layout(
    listOf(
        {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = medium(14.5), color = look.text)
                if (detail.isNotEmpty()) Text(detail, style = regular(12.5), color = look.textDim)
            }
        },
        { Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) { control() } },
    ),
    modifier.fillMaxWidth().padding(horizontal = INSET, vertical = 14.dp),
) { (words, controls), constraints ->
    val width = constraints.maxWidth
    val loose = constraints.copy(minWidth = 0, minHeight = 0)
    val held = controls.first().measure(loose)
    val taken = if (held.width == 0) 0 else held.width + 16.dp.roundToPx()
    val beside = width - taken >= 140.dp.roundToPx()
    val text = words.first().measure(loose.copy(maxWidth = if (beside) width - taken else width))
    val under = text.height + 10.dp.roundToPx()
    val height = if (beside) maxOf(text.height, held.height, 28.dp.roundToPx()) else under + held.height
    layout(width, height) {
        text.placeRelative(0, if (beside) (height - text.height) / 2 else 0)
        if (beside) held.placeRelative(width - held.width, (height - held.height) / 2) else held.placeRelative(0, under)
    }
}

/** A setting that is on or off; the whole row flips it. */
@Composable
internal fun ToggleSetting(title: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) =
    Setting(title, detail, Modifier.toggleable(on, role = Role.Switch, onValueChange = onChange)) { Switch(on) }

/** Chips in a line, or in as many as they need. */
@Composable
internal fun ChipRow(modifier: Modifier = Modifier, chips: @Composable () -> Unit) =
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { chips() }

/** A line under a setting: what it needs, or what it is doing. */
@Composable
internal fun Note(@DrawableRes icon: Int, text: String) = Row(
    Modifier.padding(start = INSET, end = INSET, bottom = 14.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    Icon(painterResource(icon), null, Modifier.size(16.dp), tint = look.accentText)
    Text(text, style = regular(12.5), color = look.textDim)
}

@Composable
internal fun Divider() = Box(Modifier.padding(horizontal = INSET).fillMaxWidth().height(1.dp).background(look.divider))

/** A slider under its name and value: the value follows the finger, and [onChange] hears where it is let go. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SliderSetting(label: String, value: Float, range: ClosedFloatingPointRange<Float>, step: Float, shown: (Float) -> String, onChange: (Float) -> Unit) {
    val state = remember(value) { SliderState(value.coerceIn(range), ((range.endInclusive - range.start) / step).roundToInt() - 1, range) }
    fun held() = (state.value / step).roundToInt() * step
    val (rail, filled, knob) = Triple(look.surfaceActive, look.accent, look.text)
    Column(Modifier.padding(start = INSET, end = INSET, bottom = 8.dp)) {
        Row {
            Text(label, Modifier.weight(1f), style = regular(14.0), color = look.textDim)
            Text(shown(held()), style = medium(14.0), color = look.text)
        }
        Slider(
            state, { state.value = it },
            Modifier.fillMaxWidth().semantics { contentDescription = label; stateDescription = shown(held()) },
            onValueChangeFinished = { onChange(held()) },
            thumb = { Box(Modifier.size(18.dp).background(knob, CircleShape)) },
            track = {
                Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                    drawRoundRect(rail, cornerRadius = CornerRadius(size.height / 2))
                    drawRoundRect(filled, size = size.copy(width = size.width * it.coercedValueAsFraction), cornerRadius = CornerRadius(size.height / 2))
                }
            },
        )
    }
}

/** A line of text to type in. [name] says what it is, for a screen reader. */
@Composable
internal fun Field(
    text: String, name: String, modifier: Modifier = Modifier, hint: String = "", secret: Boolean = false,
    type: KeyboardType = if (secret) KeyboardType.Password else KeyboardType.Ascii, onLeave: () -> Unit = {}, onText: (String) -> Unit,
) {
    val focus = LocalFocusManager.current
    BasicTextField(
        text, onText,
        modifier.onFocusChanged { if (!it.isFocused) onLeave() }.semantics { contentDescription = name },
        textStyle = regular(14.0).copy(color = look.text),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = type, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        cursorBrush = SolidColor(look.text),
        decorationBox = { field ->
            // Darker than the card, whose own colour it would vanish in.
            Box(
                Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(6.dp)).background(look.bg).padding(horizontal = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (text.isEmpty()) Text(hint, style = regular(14.0), color = look.textFaint, maxLines = 1)
                field()
            }
        },
    )
}

/** A setting typed in: taken on once typing ends, the page is left, or the app is. */
@Composable
internal fun SettingField(value: String, name: String, modifier: Modifier = Modifier, hint: String = "", type: KeyboardType = KeyboardType.Ascii, onDone: (String) -> Unit) {
    var text by remember(value) { mutableStateOf(value) }
    val done by rememberUpdatedState { if (text.trim() != value) onDone(text.trim()) }
    LifecycleStartEffect(Unit) { onStopOrDispose { done() } }
    Field(text, name, modifier, hint, type = type, onLeave = { done() }) { text = it }
}
