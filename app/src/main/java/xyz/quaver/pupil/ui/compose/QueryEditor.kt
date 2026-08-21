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

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.quaver.pupil.R
import xyz.quaver.pupil.hitomi.SearchQuery
import xyz.quaver.pupil.hitomi.getSuggestionsForQuery
import xyz.quaver.pupil.hitomi.validNamespace

private val Gray300 = Color(0xFFE0E0E0)
private val Blue300 = Color(0xFF64B5F6)
private val Red300 = Color(0xFFE57373)

//region editable state

/** Mutable mirror of [SearchQuery] so the tree can be edited in place. */
sealed interface EditableSearchQueryState {
    class Tag(
        namespace: String? = null,
        tag: String = "",
        expanded: Boolean = false,
    ) : EditableSearchQueryState {
        val namespace = mutableStateOf(namespace)
        val tag = mutableStateOf(tag)
        val expanded = mutableStateOf(expanded)
    }

    class And(queries: List<EditableSearchQueryState> = emptyList()) : EditableSearchQueryState {
        val queries = queries.toMutableStateList()
    }

    class Or(queries: List<EditableSearchQueryState> = emptyList()) : EditableSearchQueryState {
        val queries = queries.toMutableStateList()
    }

    class Not(query: EditableSearchQueryState? = null) : EditableSearchQueryState {
        val query = mutableStateOf(query)
    }

    class Root(query: EditableSearchQueryState? = null) {
        val query = mutableStateOf(query)
    }
}

private fun SearchQuery.toEditableStateInternal(): EditableSearchQueryState = when (this) {
    is SearchQuery.Tag -> EditableSearchQueryState.Tag(namespace, tag)
    is SearchQuery.And -> EditableSearchQueryState.And(queries.map { it.toEditableStateInternal() })
    is SearchQuery.Or -> EditableSearchQueryState.Or(queries.map { it.toEditableStateInternal() })
    is SearchQuery.Not -> EditableSearchQueryState.Not(query.toEditableStateInternal())
}

fun SearchQuery?.toEditableState(): EditableSearchQueryState.Root =
    EditableSearchQueryState.Root(this?.toEditableStateInternal())

private fun EditableSearchQueryState.toSearchQueryInternal(): SearchQuery? = when (this) {
    is EditableSearchQueryState.Tag ->
        if (namespace.value != null || tag.value.isNotBlank())
            SearchQuery.Tag(namespace.value, tag.value.lowercase().trim())
        else null

    is EditableSearchQueryState.And ->
        queries.mapNotNull { it.toSearchQueryInternal() }
            .let { if (it.isNotEmpty()) SearchQuery.And(it) else null }

    is EditableSearchQueryState.Or ->
        queries.mapNotNull { it.toSearchQueryInternal() }
            .let { if (it.isNotEmpty()) SearchQuery.Or(it) else null }

    is EditableSearchQueryState.Not ->
        query.value?.toSearchQueryInternal()?.let { SearchQuery.Not(it) }
}

fun EditableSearchQueryState.Root.toSearchQuery(): SearchQuery? =
    query.value?.toSearchQueryInternal()

/** Adding a second item next to a bare tag implicitly creates an AND group. */
fun coalesceTags(
    oldTag: EditableSearchQueryState.Tag?,
    newTag: EditableSearchQueryState?,
): EditableSearchQueryState? = if (oldTag != null) {
    when (newTag) {
        is EditableSearchQueryState.Tag,
        is EditableSearchQueryState.Not,
            -> EditableSearchQueryState.And(listOf(oldTag, newTag))

        is EditableSearchQueryState.And -> newTag.apply { queries.add(oldTag) }
        is EditableSearchQueryState.Or -> newTag.apply { queries.add(oldTag) }
        null -> oldTag
    }
} else newTag

//endregion

/** Suggestions for the tag currently being edited, shown beneath its field. */
@Composable
private fun TagSuggestionList(state: EditableSearchQueryState.Tag) {
    var suggestionList: List<SearchQuery.Tag>? by remember { mutableStateOf(null) }

    var namespace by state.namespace
    var tag by state.tag
    var expanded by state.expanded

    LaunchedEffect(namespace, tag) {
        suggestionList = null

        if (tag.isBlank() && namespace == null) {
            suggestionList = emptyList()
            return@LaunchedEffect
        }

        delay(200) // debounce keystrokes

        val query = if (namespace == null) tag else "$namespace:$tag"

        suggestionList = withContext(Dispatchers.IO) {
            runCatching {
                getSuggestionsForQuery(query)
                    .map { SearchQuery.Tag(it.n.ifEmpty { null }, it.s) }
                    .filterNot { it.namespace == namespace && it.tag == tag }
            }.getOrDefault(emptyList())
        }
    }

    when (val snapshot = suggestionList) {
        null -> Row(
            Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(Modifier.size(24.dp))
            Text("Loading")
        }

        else -> if (snapshot.isNotEmpty()) Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            snapshot.forEach { suggestion ->
                TagChip(
                    tag = suggestion.toString(),
                    onClick = {
                        namespace = suggestion.namespace
                        tag = suggestion.tag
                        expanded = false
                    },
                )
            }
        }
    }
}

/** A tag chip that expands in place into a text field plus suggestions. */
@Composable
fun EditableTagChip(
    state: EditableSearchQueryState.Tag,
    autoFocus: Boolean = true,
    requestScrollTo: (Float) -> Unit,
    rightIcon: @Composable RowScope.() -> Unit = { Spacer(Modifier.width(16.dp)) },
) {
    val coroutineScope = rememberCoroutineScope()

    var namespace by state.namespace
    var tag by state.tag
    var expanded by state.expanded
    var wasFocused by remember { mutableStateOf(false) }
    var positionY by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(expanded) {
        if (!expanded) wasFocused = false
    }

    val surfaceColor by animateColorAsState(
        when {
            expanded -> MaterialTheme.colorScheme.surface
            namespace == "male" -> TagColors.Male
            namespace == "female" -> TagColors.Female
            else -> MaterialTheme.colorScheme.surfaceVariant
        },
        label = "tagSurfaceColor",
    )

    val contentColor by animateColorAsState(
        when {
            expanded -> MaterialTheme.colorScheme.onSurface
            namespace == "male" || namespace == "female" -> Color.White
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        label = "tagContentColor",
    )

    Surface(
        modifier = Modifier.onGloballyPositioned { positionY = it.positionInRoot().y },
        shape = RoundedCornerShape(16.dp),
        color = surfaceColor,
        shadowElevation = 4.dp,
    ) {
        AnimatedContent(targetState = expanded, label = "openTagEditor") { targetExpanded ->
            if (!targetExpanded) {
                CompositionLocalProvider(
                    LocalContentColor provides contentColor,
                    LocalTextStyle provides MaterialTheme.typography.bodyMedium,
                ) {
                    Row(
                        modifier = Modifier
                            .height(32.dp)
                            .clickable { expanded = true },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TagChipIcon(namespace.orEmpty())
                        Text(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            text = tag.ifBlank { stringResource(R.string.search_bar_edit_tag) },
                        )
                        rightIcon()
                    }
                }
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp, bottom = 8.dp, end = 8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { expanded = false }) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Close tag editor",
                            )
                        }

                        var selection by remember(tag) { mutableStateOf(TextRange(tag.length)) }
                        var composition by remember { mutableStateOf<TextRange?>(null) }

                        val focusRequester = remember { FocusRequester() }
                        val textFieldValue = remember(tag, selection, composition) {
                            TextFieldValue(tag, selection, composition)
                        }

                        LaunchedEffect(expanded) {
                            if (autoFocus && expanded) {
                                runCatching { focusRequester.requestFocus() }
                            }
                        }

                        OutlinedTextField(
                            value = textFieldValue,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.None,
                                autoCorrectEnabled = false,
                                imeAction = ImeAction.Done,
                            ),
                            leadingIcon = { TagChipIcon(namespace.orEmpty()) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .onKeyEvent { event ->
                                    // Backspace on an empty tag drops back into the namespace.
                                    if (event.key == Key.Backspace && tag.isEmpty()) {
                                        val newTag = namespace?.dropLast(1) ?: ""
                                        namespace = null
                                        tag = newTag
                                        selection = TextRange(newTag.length)
                                        composition = null
                                        true
                                    } else false
                                }
                                .focusRequester(focusRequester)
                                .onFocusChanged { event ->
                                    if (event.isFocused) {
                                        wasFocused = true
                                        coroutineScope.launch {
                                            delay(300)
                                            requestScrollTo(positionY)
                                        }
                                    } else if (wasFocused) {
                                        expanded = false
                                    }
                                },
                            keyboardActions = KeyboardActions(onDone = { expanded = false }),
                            onValueChange = { newValue ->
                                val newTag = newValue.text
                                val possibleNamespace = newTag.dropLast(1).lowercase().trim()

                                // Typing "female:" promotes the text to a namespace.
                                tag = if (
                                    namespace == null &&
                                    newTag.endsWith(':') &&
                                    possibleNamespace in validNamespace
                                ) {
                                    namespace = possibleNamespace
                                    ""
                                } else newTag

                                selection = newValue.selection
                                composition = newValue.composition
                            },
                        )
                    }

                    TagSuggestionList(state)
                }
            }
        }
    }
}

/** "Add" chip that opens a menu of Tag / AND / OR / NOT. */
@Composable
fun NewQueryChip(
    currentQuery: EditableSearchQueryState?,
    onNewQuery: (EditableSearchQueryState) -> Unit,
) {
    var opened by remember { mutableStateOf(false) }

    @Composable
    fun NewQueryRow(
        modifier: Modifier = Modifier,
        icon: ImageVector = Icons.Default.AddCircleOutline,
        text: String,
        onClick: () -> Unit,
    ) {
        Row(
            modifier = modifier
                .height(32.dp)
                .clickable(onClick = onClick),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                modifier = Modifier
                    .padding(8.dp)
                    .size(16.dp),
                imageVector = icon,
                contentDescription = text,
            )
            Text(
                modifier = Modifier.padding(end = 16.dp),
                text = text,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    Surface(shape = RoundedCornerShape(16.dp), shadowElevation = 4.dp) {
        AnimatedContent(targetState = opened, label = "addNewQuery") { targetOpened ->
            if (targetOpened) {
                Column {
                    NewQueryRow(
                        modifier = Modifier.fillMaxWidth(),
                        icon = Icons.Default.RemoveCircleOutline,
                        text = stringResource(android.R.string.cancel),
                    ) { opened = false }

                    if (currentQuery != null &&
                        currentQuery !is EditableSearchQueryState.Tag &&
                        currentQuery !is EditableSearchQueryState.And
                    ) {
                        HorizontalDivider()
                        NewQueryRow(
                            modifier = Modifier.fillMaxWidth(),
                            text = stringResource(R.string.search_add_query_item_tag),
                        ) {
                            opened = false
                            onNewQuery(EditableSearchQueryState.Tag(expanded = true))
                        }
                    }
                    if (currentQuery !is EditableSearchQueryState.And) {
                        HorizontalDivider()
                        NewQueryRow(modifier = Modifier.fillMaxWidth(), text = "AND") {
                            opened = false
                            onNewQuery(EditableSearchQueryState.And())
                        }
                    }
                    if (currentQuery !is EditableSearchQueryState.Or) {
                        HorizontalDivider()
                        NewQueryRow(modifier = Modifier.fillMaxWidth(), text = "OR") {
                            opened = false
                            onNewQuery(EditableSearchQueryState.Or())
                        }
                    }
                    if (currentQuery !is EditableSearchQueryState.Not ||
                        currentQuery.query.value != null
                    ) {
                        HorizontalDivider()
                        NewQueryRow(modifier = Modifier.fillMaxWidth(), text = "NOT") {
                            opened = false
                            onNewQuery(EditableSearchQueryState.Not())
                        }
                    }
                }
            } else {
                NewQueryRow(text = stringResource(R.string.search_add_query_item)) { opened = true }
            }
        }
    }
}

@Composable
private fun GroupCard(
    label: String,
    containerColor: Color,
    onRemove: () -> Unit,
    content: @Composable () -> Unit,
) {
    Card(colors = CardDefaults.cardColors(containerColor = containerColor, contentColor = Color.Black)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.Start,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    label,
                    modifier = Modifier.padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.labelMedium,
                )
                Icon(
                    modifier = Modifier
                        .size(16.dp)
                        .clickable(onClick = onRemove),
                    imageVector = Icons.Default.RemoveCircleOutline,
                    contentDescription = stringResource(R.string.search_remove_query_item_description),
                )
            }
            content()
        }
    }
}

/** Appends [tag] to a slot that holds a single query, creating the AND for it. */
private fun EditableSearchQueryState?.plusTag(
    tag: EditableSearchQueryState.Tag,
): EditableSearchQueryState = when (this) {
    null -> tag
    is EditableSearchQueryState.And -> apply { queries.add(tag) }
    else -> EditableSearchQueryState.And(listOf(this, tag))
}

/**
 * The always-armed tag input that keeps a group ready for the next tag: collapsing
 * it hands what was typed to [onCommit] and immediately re-arms a fresh, focused
 * one, so a group can be filled without going back through the Add menu.
 */
@Composable
internal fun InlineTagInput(
    initiallyExpanded: Boolean,
    requestScrollTo: (Float) -> Unit,
    requestScrollBy: (Float) -> Unit,
    onCommit: (EditableSearchQueryState.Tag) -> Unit,
) {
    val draft = remember { EditableSearchQueryState.Tag(expanded = initiallyExpanded) }
    val commit by rememberUpdatedState(onCommit)

    var namespace by draft.namespace
    var tag by draft.tag
    var expanded by draft.expanded

    val offset = with(LocalDensity.current) { 40.dp.toPx() }

    LaunchedEffect(expanded) {
        if (expanded || (namespace == null && tag.isBlank())) return@LaunchedEffect

        commit(EditableSearchQueryState.Tag(namespace, tag))

        namespace = null
        tag = ""
        expanded = true
        requestScrollBy(offset)
    }

    EditableTagChip(draft, requestScrollTo = requestScrollTo)
}

@Composable
fun QueryEditorQueryView(
    state: EditableSearchQueryState,
    onQueryRemove: (EditableSearchQueryState) -> Unit,
    requestScrollTo: (Float) -> Unit,
    requestScrollBy: (Float) -> Unit,
) {
    when (state) {
        is EditableSearchQueryState.Tag -> EditableTagChip(
            state,
            requestScrollTo = requestScrollTo,
            rightIcon = {
                Icon(
                    modifier = Modifier
                        .padding(8.dp)
                        .size(16.dp)
                        .clickable { onQueryRemove(state) },
                    imageVector = Icons.Default.RemoveCircleOutline,
                    contentDescription = stringResource(R.string.search_remove_query_item_description),
                )
            },
        )

        is EditableSearchQueryState.Or -> GroupCard(
            label = "OR",
            containerColor = Blue300,
            onRemove = { onQueryRemove(state) },
        ) {
            state.queries.forEachIndexed { index, subQuery ->
                if (index != 0) Text("+", modifier = Modifier.padding(horizontal = 8.dp))
                QueryEditorQueryView(
                    subQuery,
                    onQueryRemove = { state.queries.remove(it) },
                    requestScrollTo = requestScrollTo,
                    requestScrollBy = requestScrollBy,
                )
            }
            InlineTagInput(
                initiallyExpanded = false,
                requestScrollTo = requestScrollTo,
                requestScrollBy = requestScrollBy,
            ) { state.queries.add(it) }
            NewQueryChip(state) { state.queries.add(it) }
        }

        is EditableSearchQueryState.And -> GroupCard(
            label = "AND",
            containerColor = Gray300,
            onRemove = { onQueryRemove(state) },
        ) {
            state.queries.forEach { subQuery ->
                QueryEditorQueryView(
                    subQuery,
                    onQueryRemove = { state.queries.remove(it) },
                    requestScrollTo = requestScrollTo,
                    requestScrollBy = requestScrollBy,
                )
            }
            InlineTagInput(
                initiallyExpanded = false,
                requestScrollTo = requestScrollTo,
                requestScrollBy = requestScrollBy,
            ) { state.queries.add(it) }
            NewQueryChip(state) { state.queries.add(it) }
        }

        is EditableSearchQueryState.Not -> {
            var subQueryState by state.query

            GroupCard(
                label = "-",
                containerColor = Red300,
                onRemove = { onQueryRemove(state) },
            ) {
                val snapshot = subQueryState

                if (snapshot != null) {
                    QueryEditorQueryView(
                        snapshot,
                        onQueryRemove = { subQueryState = null },
                        requestScrollTo = requestScrollTo,
                        requestScrollBy = requestScrollBy,
                    )
                }

                // Once the slot holds a group, that group carries its own input.
                if (snapshot == null || snapshot is EditableSearchQueryState.Tag) {
                    InlineTagInput(
                        initiallyExpanded = false,
                        requestScrollTo = requestScrollTo,
                        requestScrollBy = requestScrollBy,
                    ) { subQueryState = subQueryState.plusTag(it) }
                }

                if (snapshot == null) {
                    NewQueryChip(state) { subQueryState = it }
                }

                if (snapshot is EditableSearchQueryState.Tag) {
                    NewQueryChip(state) { subQueryState = coalesceTags(snapshot, it) }
                }
            }
        }
    }
}

@Composable
fun QueryEditor(
    state: EditableSearchQueryState.Root,
    modifier: Modifier = Modifier,
) {
    var rootQuery by state.query

    val scrollState = rememberScrollState()
    var topY by remember { mutableFloatStateOf(0f) }

    val scrollOffset = with(LocalDensity.current) { 16.dp.toPx() }
    val coroutineScope = rememberCoroutineScope()

    Column(
        modifier = modifier
            .onGloballyPositioned { topY = it.positionInRoot().y }
            .verticalScroll(scrollState)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val rootQuerySnapshot = rootQuery

        val requestScrollTo: (Float) -> Unit = { target ->
            val topYSnapshot = topY
            coroutineScope.launch {
                scrollState.animateScrollBy(
                    target - topYSnapshot - scrollOffset,
                    spring(stiffness = Spring.StiffnessLow),
                )
            }
        }

        val requestScrollBy: (Float) -> Unit = { value ->
            coroutineScope.launch { scrollState.animateScrollBy(value) }
        }

        if (rootQuerySnapshot != null) {
            QueryEditorQueryView(
                state = rootQuerySnapshot,
                onQueryRemove = { rootQuery = null },
                requestScrollTo = requestScrollTo,
                requestScrollBy = requestScrollBy,
            )
        }

        if (rootQuerySnapshot is EditableSearchQueryState.Tag?) {
            InlineTagInput(
                initiallyExpanded = true,
                requestScrollTo = requestScrollTo,
                requestScrollBy = requestScrollBy,
            ) { rootQuery = rootQuery.plusTag(it) }
            NewQueryChip(rootQuerySnapshot) { rootQuery = coalesceTags(rootQuerySnapshot, it) }
        }
    }
}
