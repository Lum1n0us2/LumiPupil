package xyz.quaver.pupil.ui.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.quaver.pupil.R
import xyz.quaver.pupil.settings
import xyz.quaver.pupil.util.ReadingPosition
import xyz.quaver.pupil.util.downloader.cachedTitle

@Composable
internal fun ContinueReading(position: ReadingPosition, onOpen: (Int, Int) -> Unit) = key(position.galleryID) {
    val context = LocalContext.current.applicationContext
    val title by produceState<String?>(null, position, settings.value.japaneseTitles) {
        value = withContext(Dispatchers.IO) { cachedTitle(context, position.galleryID) }
    }

    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .background(colors.primaryContainer, MaterialTheme.shapes.small)
            .clickable(role = Role.Button) { onOpen(position.galleryID, position.page) }
            .heightIn(min = 56.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(painterResource(R.drawable.book_open), contentDescription = null, tint = colors.onPrimaryContainer)
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.continue_reading, position.page, position.pageCount),
                style = MaterialTheme.typography.labelLarge,
                color = colors.onPrimaryContainer,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = title?.takeIf { it.isNotBlank() } ?: "#${position.galleryID}",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            painterResource(R.drawable.navigate_next),
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = colors.onPrimaryContainer,
        )
    }
}
