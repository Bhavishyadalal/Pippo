// LibraryTabs.kt
//
// The All / Local / Cached / Imported switch at the top of the Library, and the small pieces the
// tabs share: the two-wide card grid, the caps section label and the "Manage" pill of a tab.

package com.bhavishyadalal.pippo.ui.screens.library

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.text.style.TextAlign
import com.bhavishyadalal.pippo.ui.theme.PippoFilterColors
import com.bhavishyadalal.pippo.ui.component.RoundedHighlight

import com.bhavishyadalal.pippo.ui.theme.PippoSize

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bhavishyadalal.pippo.R
import com.bhavishyadalal.pippo.ui.screens.search.SearchColors
import com.bhavishyadalal.pippo.ui.screens.search.SearchHorizontalPadding
import com.bhavishyadalal.pippo.viewmodels.LibraryShelfKind
import com.bhavishyadalal.pippo.ui.component.RemoteFocus

/**
 * What the Library shows: everything, what plays from the phone, what the player has cached, or
 * what was imported. [shelf] is the slice of the library a tab is built from, if it is one.
 */
enum class LibraryTab(val labelRes: Int, val shelf: LibraryShelfKind? = null) {
    All(R.string.library_tab_all),
    Local(R.string.library_tab_local, LibraryShelfKind.Local),
    Cached(R.string.cached, LibraryShelfKind.Cached),
    Imported(R.string.library_tab_imported),
}

private val ChipTrackPadding = 3.dp
private val ChipGap = 2.dp
private val ChipRowGap = 6.dp

/** The tabs as small pills in a dark track, the picked one a step lighter. */
@Composable
fun LibraryTabChips(
    selected: LibraryTab,
    onSelect: (LibraryTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    // with a big font or display size the pills that don't fit wrap to a row below, each row with its own track so no empty dark patch is left beside it
    Layout(
        modifier = modifier.selectableGroup(),
        content = {
            LibraryTab.entries.forEach { _ ->
                val shape = RoundedCornerShape(percent = 50)
                Box(Modifier.background(PippoFilterColors.track, shape).border(1.dp, PippoFilterColors.border, shape))
            }
            LibraryTab.entries.forEach { tab -> LibraryTabChip(tab, isSelected = tab == selected, onSelect = onSelect) }
        },
    ) { measurables, constraints ->
        val tracks = measurables.take(LibraryTab.entries.size)
        val desiredPad = ChipTrackPadding.roundToPx()
        val pad = if (constraints.hasBoundedWidth) minOf(desiredPad, constraints.maxWidth / 2) else desiredPad
        val gap = ChipGap.roundToPx()
        val rowGap = ChipRowGap.roundToPx()
        val room = if (constraints.hasBoundedWidth) (constraints.maxWidth - pad * 2).coerceAtLeast(0) else Constraints.Infinity
        val chips = measurables.drop(LibraryTab.entries.size).map { it.measure(Constraints(maxWidth = room)) }

        // a pill stays on the current row while it fits, otherwise it starts the next one
        val rows = mutableListOf(mutableListOf<Placeable>())
        var rowWidth = 0
        chips.forEach { chip ->
            val row = rows.last()
            val widthWithChip = if (row.isEmpty()) chip.width else rowWidth + gap + chip.width
            if (row.isNotEmpty() && widthWithChip > room) {
                rows += mutableListOf(chip)
                rowWidth = chip.width
            } else {
                row += chip
                rowWidth = widthWithChip
            }
        }

        val rowHeights = rows.map { row -> row.maxOf { it.height } }
        val trackPlaceables = rows.mapIndexed { index, row ->
            val width = row.sumOf { it.width } + gap * (row.size - 1) + pad * 2
            tracks[index].measure(Constraints.fixed(width, rowHeights[index] + pad * 2))
        }
        val width = trackPlaceables.maxOf { it.width }.coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = (trackPlaceables.sumOf { it.height } + rowGap * (rows.size - 1)).coerceIn(constraints.minHeight, constraints.maxHeight)

        layout(width, height) {
            var y = 0
            rows.forEachIndexed { index, row ->
                trackPlaceables[index].placeRelative(0, y)
                var x = pad
                row.forEach { chip ->
                    chip.placeRelative(x, y + pad + (rowHeights[index] - chip.height) / 2)
                    x += chip.width + gap
                }
                y += trackPlaceables[index].height + rowGap
            }
        }
    }
}

@Composable
private fun LibraryTabChip(tab: LibraryTab, isSelected: Boolean, onSelect: (LibraryTab) -> Unit) {
    val selectedFill = PippoFilterColors.selected
    val selectedText = PippoFilterColors.onSelected
    val inactiveText = PippoFilterColors.inactive
    // Keep the label and indicator contrast stable during selection. The press
    // indication fades; selection itself snaps instead of interpolating through
    // identical foreground/background grey midpoints.
    val interaction = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(percent = 50))
            .background(if (isSelected) selectedFill else Color.Transparent)
            .selectable(
                selected = isSelected,
                role = Role.Tab,
                interactionSource = interaction,
                indication = RoundedHighlight(24.dp, color = if (isSelected) Color.Black.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.10f)),
                onClick = { onSelect(tab) },
            )
            .heightIn(min = PippoSize.TouchTarget)
            .widthIn(min = PippoSize.TouchTarget)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = stringResource(tab.labelRes),
            color = if (isSelected) selectedText else inactiveText,
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 13.sp,
                lineHeight = 18.sp,
                // Use one measured weight across states so the tab positions
                // never jump or wrap differently when selected.
                fontWeight = FontWeight.SemiBold,
            ),
            textAlign = TextAlign.Center,
        )
    }
}

/** "ALL MUSIC", "PLAYLISTS": a small caps label over a group of cards. */
@Composable
fun LibraryCapsLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        color = PippoFilterColors.secondary,
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.4.sp),
        modifier = modifier.padding(horizontal = SearchHorizontalPadding),
    )
}

/** The small centred pill at the bottom of a tab that opens its Manage sheet. */
@Composable
fun LibraryManagePill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .clip(RoundedCornerShape(percent = 50))
                .background(PippoFilterColors.track)
                .border(1.dp, PippoFilterColors.border, RoundedCornerShape(percent = 50))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = RoundedHighlight(24.dp), role = Role.Button, onClick = onClick)
                .heightIn(min = PippoSize.TouchTarget)
                .padding(horizontal = 18.dp, vertical = 6.dp),
        ) {
            Text(
                text = text,
                color = PippoFilterColors.primary,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** One card in a [LibraryCardGrid]. */
@Immutable
class LibraryCardEntry(
    val title: String,
    val count: Int,
    val covers: List<String?>,
    val onClick: () -> Unit,
    val roundCovers: Boolean = false,
    val icon: (@Composable () -> Unit)? = null,
)

/** Cards two to a row, the last one keeping its half width when it is alone. */
@Composable
fun LibraryCardGrid(entries: List<LibraryCardEntry>, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth().padding(horizontal = SearchHorizontalPadding)) {
        // Long translations and accessibility fonts need the whole card width.
        val columns = if (maxWidth < 280.dp || LocalDensity.current.fontScale > 1.3f) 1 else 2
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            entries.chunked(columns).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    pair.forEach { entry ->
                        LibraryCategoryCard(
                            title = entry.title,
                            count = entry.count,
                            covers = entry.covers,
                            onClick = entry.onClick,
                            icon = entry.icon,
                            roundCovers = entry.roundCovers,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(columns - pair.size) { Spacer(modifier = Modifier.weight(1f)) }
                }
            }
        }
    }
}
