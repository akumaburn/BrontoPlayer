package com.aemake.brontoplayer.playback

import androidx.annotation.OptIn
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.aemake.brontoplayer.data.db.ChapterEntity
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Presents a single-file audiobook to the media session so that "next" and "previous" from headsets,
 * cars and other controllers move between chapters. For a single item the stock behavior would be to
 * ignore "next" and to send "previous" to the very beginning of the book. Books without chapters
 * move by the seek intervals instead.
 */
@OptIn(UnstableApi::class)
class ChapterSkippingPlayer(
    player: Player,
    private val chapters: () -> List<ChapterEntity>,
) : ForwardingSimpleBasePlayer(player) {

    override fun getState(): State {
        val state = super.getState()
        val commands = state.availableCommands
        if (!commands.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) return state
        return state.buildUpon()
            .setAvailableCommands(commands.buildUpon().addAll(*NEXT_COMMANDS, *PREVIOUS_COMMANDS).build())
            .build()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val target = when (seekCommand) {
            in NEXT_COMMANDS -> nextPosition()
            in PREVIOUS_COMMANDS -> previousPosition()
            else -> return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
        }
        if (target != null) player.seekTo(target)
        return Futures.immediateVoidFuture()
    }

    private fun nextPosition(): Long? {
        val list = chapters()
        if (list.size > 1) return ChapterNavigator.nextStart(list, player.currentPosition)
        val target = player.currentPosition + player.seekForwardIncrement
        return if (player.duration > 0L) target.coerceAtMost(player.duration) else target
    }

    private fun previousPosition(): Long? {
        val list = chapters()
        if (list.size > 1) return ChapterNavigator.previousStart(list, player.currentPosition)
        return (player.currentPosition - player.seekBackIncrement).coerceAtLeast(0L)
    }

    private companion object {
        val NEXT_COMMANDS = intArrayOf(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        val PREVIOUS_COMMANDS = intArrayOf(Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
    }
}
