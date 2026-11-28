package org.prashisalive.smartremote.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.prashisalive.smartremote.remote.RemoteScreen
import org.prashisalive.smartremote.sheets.AppsSheet
import org.prashisalive.smartremote.sheets.InputsSheet
import org.prashisalive.smartremote.sheets.MenuSheet
import org.prashisalive.smartremote.sheets.NumpadSheet
import org.prashisalive.smartremote.sheets.SetupScreen
import org.prashisalive.smartremote.support.Theme

/**
 * The remote, with the sheets over it and the setup screen covering it on first run (port of `RootView`).
 * On the remote itself, toasts show in its status line; sheets and setup show them as a pill at the top.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Root(model: RemoteModel) {
    RemoteScreen(model)

    val route = model.sheet
    if (route != null) {
        // Apps and the menu get the whole height at once; the others fit their content.
        val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { model.sheet = null },
            sheetState = state,
            containerColor = Theme.sheet,
            contentColor = Theme.text,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            scrimColor = Color.Black.copy(alpha = 0.5f),
        ) {
            Box {
                when (route) {
                    SheetRoute.Menu -> MenuSheet(model)
                    SheetRoute.Apps -> AppsSheet(model)
                    SheetRoute.Inputs -> InputsSheet(model)
                    SheetRoute.Numpad -> NumpadSheet(model)
                }
                ToastPill(model.toast)
            }
        }
    }

    if (model.showSetup) {
        Box(Modifier.background(Theme.bg)) {
            SetupScreen(model)
            ToastPill(model.toast)
        }
    }
}

/** The small message pill for sheets and the setup screen (the web app's `#toast`), dropping in at the top. */
@Composable
fun BoxScope.ToastPill(toast: ToastMessage?) {
    var shown by remember { mutableStateOf(toast) }
    if (toast != null) shown = toast
    val view = LocalView.current
    LaunchedEffect(toast?.id) { toast?.let { view.announceForAccessibility(it.text) } }
    AnimatedVisibility(
        visible = toast != null,
        modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp, start = 24.dp, end = 24.dp),
        enter = slideInVertically(Theme.moveSpring()) { -it } + fadeIn(),
        exit = slideOutVertically(Theme.moveSpring()) { -it } + fadeOut(),
    ) {
        Text(
            shown?.text.orEmpty(),
            color = Theme.text,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .semantics { liveRegion = LiveRegionMode.Polite }
                .shadow(16.dp, CircleShape)
                .background(Color(0xF03A3A3D), CircleShape)
                .border(1.dp, Color.White.copy(alpha = 0.08f), CircleShape)
                .padding(horizontal = 18.dp, vertical = 11.dp),
        )
    }
}
