package com.bhavishyadalal.pippo.ui.screens.audiolab

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bhavishyadalal.pippo.ui.component.ReorderableRows
import com.bhavishyadalal.pippo.ui.theme.InterFontFamily

private val RowGap = 6.dp

@Composable
fun ProviderOrder(
    order: List<String>,
    name: (String) -> String,
    logo: (String) -> Int?,
    usable: (String) -> Boolean,
    onReorder: (List<String>) -> Unit,
    showMoveMenuOnTap: Boolean = false,
    /** the small line under a provider's name */
    status: (String) -> String? = { null },
    onTap: (String) -> Unit = {},
    onCommit: ((List<String>, (Boolean) -> Unit) -> Unit)? = null,
) {
    val rowHeight = 68.dp + 26.dp * (LocalDensity.current.fontScale - 1f).coerceAtLeast(0f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(30.dp))
            .background(Color(0xFF121214))
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(30.dp))
            .padding(8.dp),
    ) {
        ReorderableRows(order, rowHeight, RowGap, name, onReorder, showMoveMenuOnTap = showMoveMenuOnTap, onCommit = onCommit) { id, index, isDragged, rowModifier, handle ->
            val on = usable(id)
            val rowShape = RoundedCornerShape(22.dp)
            Row(
                modifier = rowModifier
                    .clip(rowShape)
                    .background(if (isDragged) Color(0xFF29292E) else Color(0xFF1B1B1E))
                    .border(1.dp, Color.White.copy(alpha = if (isDragged) 0.22f else 0.06f), rowShape)
                    .padding(end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f)
                        .fillMaxHeight()
                        .clickable { onTap(id) }
                        .padding(start = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = (index + 1).toString(),
                        color = if (index == 0 && on) Color.White else LabColors.Secondary,
                        fontFamily = InterFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    val providerName = name(id)
                    Box(Modifier.graphicsLayer { alpha = if (on) 1f else 0.55f }) {
                        ProviderLogo(logo(id), size = 34, name = providerName)
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            providerName, fontFamily = InterFontFamily, fontWeight = FontWeight.Bold,
                            fontSize = 15.sp, color = Color.White.copy(alpha = if (on) 1f else 0.68f),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        status(id)?.let {
                            Text(it, fontFamily = InterFontFamily, fontSize = 11.sp, color = LabColors.Secondary,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                handle()
            }
        }
    }
}
