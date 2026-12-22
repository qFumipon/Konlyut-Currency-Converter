package com.maxim.currency.desktop

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable internal fun DesktopList(
    modifier: Modifier = Modifier, state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(), verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: LazyListScope.() -> Unit
) {
    Box(modifier.fillMaxWidth()) {
        LazyColumn(Modifier.fillMaxSize().padding(end = 10.dp), state = state,
            contentPadding = contentPadding, verticalArrangement = verticalArrangement, content = content)
        VerticalScrollbar(rememberScrollbarAdapter(state), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

@Composable internal fun DesktopScroll(modifier: Modifier, verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit) {
    val state = rememberScrollState()
    Box(modifier) {
        Column(Modifier.fillMaxWidth().padding(end = 10.dp).verticalScroll(state),
            verticalArrangement = verticalArrangement, content = content)
        VerticalScrollbar(rememberScrollbarAdapter(state), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

// Desktop also focuses controls on mouse clicks. Keep focus for Tab traversal,
// but only draw the extra outline when the user navigates with the keyboard.
@OptIn(ExperimentalComposeUiApi::class)
private fun Modifier.focusOrigin(pointer: MutableState<Boolean>) = this
    .onPointerEvent(PointerEventType.Press, PointerEventPass.Initial) { pointer.value = true }
    .onFocusChanged { if (!it.isFocused) pointer.value = false }
    .onPreviewKeyEvent { pointer.value = false; false }

@Composable internal fun DesktopSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean = true) {
    val source = remember { MutableInteractionSource() }
    val pointer = remember { mutableStateOf(false) }
    val focused = source.collectIsFocusedAsState().value && !pointer.value
    val pressed by source.collectIsPressedAsState()
    val hovered by source.collectIsHoveredAsState()
    val colors = MaterialTheme.colorScheme
    val ink = if (checked || hovered || focused) colors.primary else colors.onSurfaceVariant
    Box(Modifier.size(46.dp, 34.dp)
        .focusOrigin(pointer)
        .toggleable(checked, interactionSource = source, indication = null, enabled = enabled,
            role = Role.Switch, onValueChange = onCheckedChange)
        .then(if (focused) Modifier.border(1.dp, ink, RoundedCornerShape(4.dp)) else Modifier),
        contentAlignment = Alignment.Center) {
        val tone = ink.copy(alpha = if (!enabled) .4f else if (pressed) .75f else 1f)
        Box(Modifier.size(36.dp, 20.dp).background(if (checked) tone else Color.Transparent, CircleShape)
            .border(1.dp, tone, CircleShape).padding(4.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart) {
            Box(Modifier.size(12.dp).background(if (checked) colors.onPrimary else tone, CircleShape))
        }
    }
}

@Composable internal fun DesktopButton(onClick: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, primary: Boolean = false, guarded: Boolean = false,
    content: @Composable RowScope.() -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pointer = remember { mutableStateOf(false) }
    val focused = source.collectIsFocusedAsState().value && !pointer.value
    val hover by source.collectIsHoveredAsState()
    val colors = MaterialTheme.colorScheme
    val ink = if (guarded) colors.error else colors.primary
    Button(onClick, modifier.heightIn(min = 32.dp).focusOrigin(pointer).onPreviewKeyEvent {
        guarded && (it.key == Key.Enter || it.key == Key.NumPadEnter)
    }, enabled = enabled, interactionSource = source,
        shape = RoundedCornerShape(5.dp), contentPadding = PaddingValues(horizontal = 11.dp, vertical = 5.dp),
        border = BorderStroke(if (focused) 2.dp else 1.dp,
            if (focused && primary) colors.onSurface else if (hover || focused || primary) ink else colors.outline.copy(alpha = .55f)),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary) ink else if (hover) colors.primaryContainer else colors.surface,
            contentColor = if (primary) colors.onPrimary else ink), content = content)
}

@Composable internal fun DesktopDialog(onDismissRequest: () -> Unit,
    title: @Composable () -> Unit, text: @Composable () -> Unit,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    dismissButton: (@Composable () -> Unit)? = null, confirmButton: @Composable () -> Unit) {
    Dialog(onDismissRequest, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(10.dp).widthIn(max = 540.dp).fillMaxWidth(),
            shape = RoundedCornerShape(9.dp), color = containerColor,
            contentColor = MaterialTheme.colorScheme.onSurface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ProvideTextStyle(MaterialTheme.typography.titleMedium) { title() }
                Box(Modifier.weight(1f, fill = false).fillMaxWidth()) {
                    ProvideTextStyle(MaterialTheme.typography.bodyMedium) { text() }
                }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    dismissButton?.invoke()
                    confirmButton()
                }
            }
        }
    }
}

internal fun desktopType() = Typography(
    bodyLarge = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodyMedium = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = androidx.compose.ui.text.TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = androidx.compose.ui.text.TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
    titleLarge = androidx.compose.ui.text.TextStyle(fontSize = 17.sp, lineHeight = 23.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
    titleMedium = androidx.compose.ui.text.TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
)
