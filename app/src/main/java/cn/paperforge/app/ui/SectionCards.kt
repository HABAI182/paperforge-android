package cn.paperforge.app.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun SectionCardGrid(
    sections: List<WorkspaceSection>,
    selectedId: String? = null,
    onSelect: (String) -> Unit,
) {
    val columns =
        if (LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale >= 330) 2
        else 1
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        sections.chunked(columns).forEachIndexed { rowIndex, row ->
            Row(
                Modifier.height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                row.forEachIndexed { col, section ->
                    val motion = LocalPaperMotion.current
                    val interaction = remember(section.id) { MutableInteractionSource() }
                    val pressed by interaction.collectIsPressedAsState()
                    val press by
                        animateFloatAsState(
                            if (pressed && !motion.reduced) .975f else 1f,
                            spring(dampingRatio = .88f, stiffness = 650f),
                            label = "card-press",
                        )
                    val navigation = expansionAction { onSelect(section.id) }
                    Card(
                        onClick = navigation.onClick,
                        interactionSource = interaction,
                        modifier =
                            Modifier.weight(1f)
                                .fillMaxHeight()
                                .then(navigation.modifier)
                                .graphicsLayer {
                                    scaleX = press
                                    scaleY = press
                                },
                        shape = MaterialTheme.shapes.large,
                        border =
                            if (section.id == selectedId)
                                BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                            else null,
                        colors =
                            CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                            ),
                    ) {
                        if (columns == 1)
                            Row(
                                Modifier.fillMaxWidth().padding(18.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                Icon(section.icon, null, tint = MaterialTheme.colorScheme.primary)
                                Column(
                                    Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Text(
                                        section.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        section.detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        else
                            Column(
                                Modifier.fillMaxWidth().padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    shape = MaterialTheme.shapes.small,
                                ) {
                                    Icon(
                                        section.icon,
                                        null,
                                        Modifier.padding(10.dp).size(24.dp),
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                }
                                Text(
                                    section.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    section.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    minLines = 2,
                                )
                            }
                    }
                }
                if (row.size < columns) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
internal fun PreferenceBlock(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            content()
        }
    }
}

@Composable
internal fun SpaciousToolDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit = {},
) {
    Dialog(onDismissRequest, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.fillMaxWidth().fillMaxHeight(.9f).padding(horizontal = 12.dp),
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            BoxWithConstraints {
                val compact = maxHeight < 420.dp && LocalDensity.current.fontScale > 1.3f
                val compactBodyHeight = (maxHeight * .5f).coerceAtLeast(160.dp)
                Column(
                    Modifier.fillMaxSize()
                        .padding(20.dp)
                        .then(
                            if (compact) Modifier.verticalScroll(rememberScrollState())
                            else Modifier
                        ),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    ProvideTextStyle(MaterialTheme.typography.titleLarge) { title() }
                    Box(
                        (if (compact) Modifier.height(compactBodyHeight) else Modifier.weight(1f))
                            .fillMaxWidth()
                    ) {
                        text()
                    }
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        dismissButton()
                        confirmButton()
                    }
                }
            }
        }
    }
}
