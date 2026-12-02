// the pieces app behaviour, playback and now playing build their rows from

package com.bhavishyadalal.pippo.ui.screens.settings

import androidx.compose.material3.MaterialTheme
import com.bhavishyadalal.pippo.ui.theme.PippoSpacing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bhavishyadalal.pippo.R
import com.bhavishyadalal.pippo.ui.component.AppSwitch
import com.bhavishyadalal.pippo.ui.component.SettingsGroup
import com.bhavishyadalal.pippo.ui.component.SettingsGroupStyle
import com.bhavishyadalal.pippo.ui.component.SettingsItem
import com.bhavishyadalal.pippo.ui.theme.InterFontFamily

// a section's title (if it has one) and its grouped rows, left out whole when the search hides every row
@Composable
internal fun SettingsSection(title: String?, items: List<SettingsItem>) {
    if (items.none { it.isVisible }) return
    if (title != null) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(bottom = 10.dp, start = 4.dp),
        )
    }
    SettingsGroup(style = SettingsGroupStyle.Grouped, items = items)
    Spacer(Modifier.height(PippoSpacing.Page))
}

internal fun List<SettingsItem>.matching(query: String): List<SettingsItem> {
    if (query.isBlank()) return this
    val needle = query.trim()
    fun matches(item: SettingsItem) = listOfNotNull(
        item.highlightKey, item.searchText, item.descriptionText, item.detail,
    ).any { it.contains(needle, ignoreCase = true) }
    // Keep parent/child identity even when only a child matches. Hidden matches
    // reveal their parent instead of silently presenting an empty group.
    val result = mutableListOf<SettingsItem>()
    var index = 0
    while (index < size) {
        val parent = this[index++]
        val children = mutableListOf<SettingsItem>()
        while (index < size && this[index].isSubOption) children.add(this[index++])
        val parentMatches = matches(parent)
        val matchingChildren = children.filter(::matches)
        if (parent.isVisible && (parentMatches || matchingChildren.isNotEmpty())) {
            result.add(parent)
            result.addAll(if (parentMatches) children else matchingChildren)
        }
    }
    return result
}

// a row title with its value on the right, for the rows with a slider under them
@Composable
internal fun ValueTitle(title: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, modifier = Modifier.weight(1f).padding(end = 8.dp))
        Text(
            text = value,
            fontFamily = InterFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// one switch row: key is the english name search results point at, subOptionOf tucks it under a parent that's on
internal fun switchItem(
    key: String,
    title: String,
    description: String,
    icon: Painter,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    detail: String? = null,
    subOptionOf: Boolean? = null,
    visible: Boolean = true,
) = SettingsItem(
    title = { Text(title) },
    highlightKey = key,
    searchText = title,
    descriptionText = description,
    detail = detail,
    icon = icon,
    iconShape = CircleShape,
    isVisible = visible && subOptionOf != false,
    isSubOption = subOptionOf != null,
    toggleState = checked,
    onClick = { onCheckedChange(!checked) },
    trailingContent = {
        AppSwitch(checked = checked, onCheckedChange = null, enabled = subOptionOf != false)
    },
)

// a row that opens another page, with the little arrow on the right
internal fun linkItem(
    key: String,
    title: String,
    description: String,
    icon: Painter,
    onClick: () -> Unit,
    visible: Boolean = true,
    isSubOption: Boolean = false,
) = SettingsItem(
    title = { Text(title) },
    highlightKey = key,
    searchText = title,
    descriptionText = description,
    icon = icon,
    iconShape = CircleShape,
    isVisible = visible,
    isSubOption = isSubOption,
    onClick = onClick,
    trailingContent = { NextArrow() },
)

@Composable
private fun NextArrow() {
    Icon(
        painter = painterResource(R.drawable.navigate_next),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(20.dp),
    )
}
