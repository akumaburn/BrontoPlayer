package com.aemake.brontoplayer.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import com.aemake.brontoplayer.R

/** Smallest comfortable touch target; the chapter buttons always have this size. */
private val MIN_BUTTON_SIZE = 48.dp
private val SEEK_BUTTON_SIZE = 58.dp
private val PLAY_BUTTON_SIZE = 84.dp

/** Row widths with every button at its smallest and at its full size. */
private val MIN_ROW_WIDTH = MIN_BUTTON_SIZE * 5
private val FULL_ROW_WIDTH = MIN_BUTTON_SIZE * 2 + SEEK_BUTTON_SIZE * 2 + PLAY_BUTTON_SIZE

/** Chapter, seek and play buttons. The larger ones shrink in windows too narrow for all of them. */
@Composable
fun TransportControls(
    showPause: Boolean,
    isBuffering: Boolean,
    rewindSeconds: Int,
    forwardSeconds: Int,
    hasNextChapter: Boolean,
    onPlayPause: () -> Unit,
    onRewind: () -> Unit,
    onFastForward: () -> Unit,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val room = ((maxWidth - MIN_ROW_WIDTH) / (FULL_ROW_WIDTH - MIN_ROW_WIDTH)).coerceIn(0f, 1f)
        val seekButtonSize = lerp(MIN_BUTTON_SIZE, SEEK_BUTTON_SIZE, room)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChapterButton(Icons.Filled.SkipPrevious, stringResource(R.string.previous_chapter), onPreviousChapter)
            SeekButton(Icons.Filled.FastRewind, rewindSeconds, stringResource(R.string.rewind), seekButtonSize, onRewind)
            PlayPauseButton(showPause, isBuffering, lerp(MIN_BUTTON_SIZE, PLAY_BUTTON_SIZE, room), onPlayPause)
            SeekButton(
                Icons.Filled.FastForward,
                forwardSeconds,
                stringResource(R.string.fast_forward),
                seekButtonSize,
                onFastForward,
            )
            ChapterButton(Icons.Filled.SkipNext, stringResource(R.string.next_chapter), onNextChapter, hasNextChapter)
        }
    }
}

@Composable
private fun ChapterButton(icon: ImageVector, contentDescription: String, onClick: () -> Unit, enabled: Boolean = true) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(MIN_BUTTON_SIZE)) {
        Icon(icon, contentDescription = contentDescription, modifier = Modifier.size(34.dp))
    }
}

@Composable
private fun PlayPauseButton(showPause: Boolean, isBuffering: Boolean, size: Dp, onClick: () -> Unit) {
    val label = stringResource(if (showPause) R.string.pause else R.string.play)
    FilledIconButton(
        onClick = onClick,
        modifier = Modifier.size(size).semantics { contentDescription = label },
        shape = CircleShape,
    ) {
        if (isBuffering) {
            CircularProgressIndicator(
                modifier = Modifier.size(size * 0.43f),
                color = LocalContentColor.current,
                strokeWidth = 3.dp,
            )
        } else {
            Icon(
                imageVector = if (showPause) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(size * 0.52f),
            )
        }
    }
}

@Composable
private fun SeekButton(icon: ImageVector, seconds: Int, contentDescription: String, size: Dp, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(size)) {
            Icon(icon, contentDescription = contentDescription, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.height(2.dp))
        Text(
            stringResource(R.string.setting_seconds, seconds),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
