package cn.paperforge.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import cn.paperforge.app.model.SpreadPick

/**
 * 扫描文档 mode with an open book or notebook in view: 只要这一页 / 两页都要. Preselected by aim (see [SpreadPick]); a
 * tap holds until the book leaves the view. The outline on screen shows the choice before anything is taken.
 */
@Composable
internal fun SpreadPickChips(live: SpreadPick.Live, choice: String?, onChoice: (String) -> Unit) {
    val effective = SpreadPick.effective(live, choice)
    Row(
        Modifier.background(Color.Black.copy(alpha = .55f), MaterialTheme.shapes.large)
            .padding(horizontal = 10.dp, vertical = 2.dp)
            .testTag("spread-pick"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("打开的书", color = Color.White, style = MaterialTheme.typography.labelMedium)
        CameraChip(
            selected = effective != SpreadPick.BOTH,
            onClick = { onChoice(SpreadPick.PAGE) },
            label = "只要这一页",
            modifier =
                Modifier.testTag("spread-page").semantics {
                    stateDescription =
                        when (effective) {
                            SpreadPick.LEFT -> "保留左页"
                            SpreadPick.RIGHT -> "保留右页"
                            else -> "未选"
                        }
                },
        )
        CameraChip(
            selected = effective == SpreadPick.BOTH,
            onClick = { onChoice(SpreadPick.BOTH) },
            label = "两页都要",
            modifier = Modifier.testTag("spread-both"),
        )
    }
}

/**
 * The one chip style over the viewfinder (自动/手动, 不裁切, 只要这一页/两页都要): the same dark container, the same
 * selected green, the theme's large corner and white text, so the controls read as one set.
 */
@Composable
internal fun CameraChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, color = Color.White) },
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        colors =
            FilterChipDefaults.filterChipColors(
                containerColor = Color(0xFF24302D),
                selectedContainerColor = Color(0xFF235A4A),
            ),
    )
}
