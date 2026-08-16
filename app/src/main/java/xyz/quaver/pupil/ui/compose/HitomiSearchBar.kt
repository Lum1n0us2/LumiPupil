/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2019  tom5079
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package xyz.quaver.pupil.ui.compose

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Female
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Male
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import kotlinx.coroutines.delay
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester

enum class HitomiSearchBarState {
    NORMAL,
    SEARCH,
}

private val iconMap: Map<String, ImageVector> = mapOf(
    "female" to Icons.Default.Female,
    "male" to Icons.Default.Male,
    "artist" to Icons.Default.Brush,
    "group" to Icons.Default.Group,
    "character" to Icons.Default.Face,
    "series" to Icons.Default.Book,
    "type" to Icons.Default.Folder,
    "language" to Icons.Default.Translate,
    "tag" to Icons.AutoMirrored.Filled.Label,
)

private val Pink600 = Color(0xFFD81B60)
private val Blue700 = Color(0xFF1976D2)
private val Orange500 = Color(0xFFFF9800)

@Composable
private fun TagChipIcon(area: String) {
    val icon = iconMap[area]

    if (icon != null)
        Icon(
            icon,
            contentDescription = null,
            modifier = Modifier
                .padding(4.dp)
                .size(24.dp),
        )
    else
        Spacer(Modifier.width(16.dp))
}

/**
 * Namespace-coloured chip: male is blue, female is pink, a favourited tag is
 * orange, everything else takes the surface colour.
 */
@Composable
fun TagChip(
    tag: String,
    isFavorite: Boolean = false,
    enabled: Boolean = true,
    onClick: (String) -> Unit = { },
    leftIcon: @Composable (String, String) -> Unit = { area, _ -> TagChipIcon(area) },
    rightIcon: @Composable (String, String) -> Unit = { _, _ -> Spacer(Modifier.width(16.dp)) },
    content: @Composable (String, String) -> Unit = { _, tagPart -> Text(tagPart) },
) {
    val (area, tagPart) = tag.split(':', limit = 2).let {
        if (it.size == 1 || it[0] !in iconMap.keys) listOf("", tag) else it
    }

    val surfaceColor = if (isFavorite) Orange500 else when (area) {
        "male" -> Blue700
        "female" -> Pink600
        else -> MaterialTheme.colorScheme.surfaceVariant
    }

    val contentColor =
        if (surfaceColor == MaterialTheme.colorScheme.surfaceVariant)
            MaterialTheme.colorScheme.onSurfaceVariant
        else
            Color.White

    val inner = @Composable {
        CompositionLocalProvider(
            LocalContentColor provides contentColor,
            LocalTextStyle provides MaterialTheme.typography.bodyMedium,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                leftIcon(area, tagPart)
                content(area, tagPart)
                rightIcon(area, tagPart)
            }
        }
    }

    val shape = RoundedCornerShape(16.dp)
    val modifier = Modifier.height(32.dp)

    if (enabled)
        Surface(
            modifier = modifier,
            shape = shape,
            color = surfaceColor,
            shadowElevation = 8.dp,
            onClick = { onClick(tag) },
            content = inner,
        )
    else
        Surface(
            modifier = modifier,
            shape = shape,
            color = surfaceColor,
            shadowElevation = 8.dp,
            content = inner,
        )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagGroup(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    FlowRow(
        modifier = modifier.padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        content = { content() },
    )
}

/** Collapsed state: the active query as a horizontally scrolling chip row. */
@Composable
private fun Normal(query: List<String>, actions: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.height(48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(8.dp))

            if (query.isEmpty())
                Text("Search...", style = MaterialTheme.typography.titleMedium)

            query.forEach { tag ->
                TagChip(tag.replace('_', ' '), enabled = false)
            }
        }

        Row(content = actions)
    }
}

/** Expanded state: edit the query, pin defaults, pick from suggestions. */
@Composable
private fun SearchContent(
    tags: List<String>,
    onTagsChange: (List<String>) -> Unit,
    defaultTags: List<String>,
    onDefaultTagsChange: (List<String>) -> Unit,
    favoriteTags: Set<String>,
    onFavoriteToggle: (String) -> Unit,
    text: String,
    onTextChange: (String) -> Unit,
    suggestions: List<String>,
    focusRequester: FocusRequester,
) {
    Column(verticalArrangement = Arrangement.SpaceBetween) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Query")
                TextButton(onClick = { onTagsChange(emptyList()) }) { Text("Clear") }
            }

            if (tags.isNotEmpty() || defaultTags.isNotEmpty()) {
                TagGroup {
                    tags.forEach { tag ->
                        TagChip(
                            tag,
                            rightIcon = { _, _ ->
                                Row(
                                    modifier = Modifier.padding(8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Cancel,
                                        contentDescription = "Remove tag",
                                        modifier = Modifier
                                            .size(16.dp)
                                            .clip(CircleShape)
                                            .clickable { onTagsChange(tags.filterNot { it == tag }) },
                                    )
                                    Icon(
                                        Icons.Default.PushPin,
                                        contentDescription = "Pin as default",
                                        modifier = Modifier
                                            .size(16.dp)
                                            .clip(CircleShape)
                                            .clickable {
                                                onTagsChange(tags.filterNot { it == tag })
                                                onDefaultTagsChange(defaultTags + tag)
                                            },
                                    )
                                }
                            },
                        )
                    }

                    defaultTags.forEach { tag ->
                        TagChip(
                            tag,
                            rightIcon = { _, _ ->
                                Icon(
                                    Icons.Default.Cancel,
                                    contentDescription = "Remove default tag",
                                    modifier = Modifier
                                        .padding(8.dp)
                                        .size(16.dp)
                                        .clip(CircleShape)
                                        .clickable {
                                            onDefaultTagsChange(defaultTags.filterNot { it == tag })
                                        },
                                )
                            },
                        )
                    }
                }
            } else {
                ErrorMessage(
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    kaomoji = "(＊´д｀)??",
                ) {
                    Text("Empty Search")
                }
            }

            if (suggestions.isNotEmpty()) {
                HorizontalDivider()
                Text("Suggestions")
                TagGroup {
                    suggestions.forEach { suggestion ->
                        val isFavorite = suggestion in favoriteTags

                        TagChip(
                            suggestion,
                            isFavorite = isFavorite,
                            rightIcon = { _, _ ->
                                Icon(
                                    if (isFavorite) Icons.Default.Star else Icons.Default.StarOutline,
                                    contentDescription = "Toggle favorite",
                                    modifier = Modifier
                                        .padding(8.dp)
                                        .size(16.dp)
                                        .clip(CircleShape)
                                        .clickable { onFavoriteToggle(suggestion) },
                                )
                            },
                            onClick = {
                                onTextChange("")
                                onTagsChange(tags + it)
                            },
                        )
                    }
                }
            }
        }

        TextField(
            value = text,
            onValueChange = onTextChange,
            modifier = Modifier
                .focusRequester(focusRequester)
                .fillMaxWidth(),
            placeholder = { Text("Search...") },
            singleLine = true,
            trailingIcon = {
                IconButton(onClick = { onTextChange("") }) {
                    Icon(Icons.Default.Cancel, contentDescription = "Clear text")
                }
            },
        )
    }
}

@Composable
private fun Scrim(color: Color, onDismiss: () -> Unit, visible: Boolean) {
    val alpha by animateFloatAsState(if (visible) 1f else 0f, label = "scrimAlpha")

    if (alpha == 0f) return

    Canvas(
        Modifier
            .fillMaxSize()
            .then(if (visible) Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ) else Modifier)
    ) {
        drawRect(color = color, alpha = alpha)
    }
}

/**
 * Floating search bar that expands over [content].
 *
 * [topOffset] is driven by the result list's nested scroll so the bar slides
 * away as you scroll down.
 */
@Composable
fun HitomiSearchBar(
    tags: List<String>,
    onTagsChange: (List<String>) -> Unit,
    defaultTags: List<String>,
    onDefaultTagsChange: (List<String>) -> Unit,
    favoriteTags: Set<String>,
    onFavoriteToggle: (String) -> Unit,
    text: String,
    onTextChange: (String) -> Unit,
    suggestions: List<String>,
    topOffset: Int,
    onTopOffsetChange: (Int) -> Unit,
    state: HitomiSearchBarState,
    onStateChange: (HitomiSearchBarState) -> Unit,
    actions: @Composable RowScope.() -> Unit,
    content: @Composable () -> Unit,
) {
    val isFocused = state != HitomiSearchBarState.NORMAL
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(state) {
        if (isFocused && topOffset != 0) {
            AnimationState(Int.VectorConverter, topOffset).animateTo(0) {
                onTopOffsetChange(value)
            }
        }

        if (state == HitomiSearchBarState.SEARCH) {
            // The field isn't attached on the first frame after expanding.
            repeat(20) {
                runCatching { focusRequester.requestFocus() }.onSuccess { return@LaunchedEffect }
                delay(50)
            }
        }
    }

    BackHandler(isFocused) { onStateChange(HitomiSearchBarState.NORMAL) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val transition = updateTransition(isFocused, label = "searchBarFocused")
        val width by transition.animateDp(label = "searchBarWidth") { focused ->
            if (focused) min(maxWidth, 1000.dp) else maxWidth
        }
        val height by transition.animateDp(label = "searchBarHeight") { focused ->
            if (focused) maxHeight else 64.dp
        }
        val padding by transition.animateDp(label = "searchBarPadding") { focused ->
            if (focused) 16.dp else 8.dp
        }

        content()

        Scrim(
            color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f),
            onDismiss = { onStateChange(HitomiSearchBarState.NORMAL) },
            visible = isFocused,
        )

        val interactionSource = remember { MutableInteractionSource() }

        Card(
            modifier = Modifier
                .statusBarsPadding()
                .imePadding()
                .width(width)
                .height(height)
                .padding(padding)
                .align(Alignment.TopCenter)
                .absoluteOffset { IntOffset(0, topOffset) }
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                ) {
                    onStateChange(
                        if (isFocused) HitomiSearchBarState.NORMAL else HitomiSearchBarState.SEARCH
                    )
                },
            elevation = CardDefaults.cardElevation(if (isFocused) 16.dp else 8.dp),
        ) {
            when (state) {
                HitomiSearchBarState.NORMAL -> Normal(tags, actions)
                HitomiSearchBarState.SEARCH -> SearchContent(
                    tags = tags,
                    onTagsChange = onTagsChange,
                    defaultTags = defaultTags,
                    onDefaultTagsChange = onDefaultTagsChange,
                    favoriteTags = favoriteTags,
                    onFavoriteToggle = onFavoriteToggle,
                    text = text,
                    onTextChange = onTextChange,
                    suggestions = suggestions,
                    focusRequester = focusRequester,
                )
            }
        }
    }
}
