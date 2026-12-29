package com.androidagent.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidagent.ui.theme.LocalTerminalPalette

/**
 * 通用「完整详情」底部面板（终端风格）— 供工具执行结果与 ov-search 复用：
 * 点击对应工具面板的「详情」→ 弹出完整参数/结果正文。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DetailSheet(
    title: String,
    body: String,
    onDismiss: () -> Unit,
) {
    val p = LocalTerminalPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = p.elevated,
        dragHandle = { BottomSheetDefaults.DragHandle(color = p.panelBorder) },
    ) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(
                "▸ $title",
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = p.accent,
                modifier = Modifier.padding(bottom = 12.dp),
            )
            SelectionContainer {
                Text(
                    body,
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 18.sp,
                    color = p.textSecondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 480.dp)
                        .verticalScroll(rememberScrollState()),
                )
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}
