package cn.paperforge.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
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
    val colors =
        FilterChipDefaults.filterChipColors(
            containerColor = Color(0xFF24302D),
            selectedContainerColor = Color(0xFF235A4A),
        )
    Row(
        Modifier.background(Color.Black.copy(alpha = .55f), RoundedCornerShape(20.dp))
            .padding(horizontal = 10.dp, vertical = 2.dp)
            .testTag("spread-pick"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("打开的书", color = Color.White, style = MaterialTheme.typography.labelMedium)
        FilterChip(
            selected = effective != SpreadPick.BOTH,
            onClick = { onChoice(SpreadPick.PAGE) },
            label = { Text("只要这一页", color = Color.White) },
            colors = colors,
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
        FilterChip(
            selected = effective == SpreadPick.BOTH,
            onClick = { onChoice(SpreadPick.BOTH) },
            label = { Text("两页都要", color = Color.White) },
            colors = colors,
            modifier = Modifier.testTag("spread-both"),
        )
    }
}
