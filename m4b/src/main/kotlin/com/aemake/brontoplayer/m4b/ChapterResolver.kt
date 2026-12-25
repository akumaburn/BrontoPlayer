package com.aemake.brontoplayer.m4b

/** Far above any real audiobook; keeps the chapter list of a hostile file small enough for a phone. */
internal const val MAX_CHAPTERS = 100_000

/** A chapter marker as stored in the file, before ordering and end times are worked out. */
internal class RawChapter(val title: String, val startMs: Long)

/** Chooses between the chapter lists a file contains and turns the chosen one into [M4bChapter]s. */
internal class ChapterResolver(boxes: BoxReader, private val movie: Movie) {

    private val textTracks = TextTrackReader(boxes, movie.header?.timescale ?: 0L)

    class Selection(val chapters: List<RawChapter>, val source: ChapterSource)

    /**
     * In order of preference:
     *  1. a text track some other track names as its chapters (`tref`/`chap`);
     *  2. a Nero `chpl` list;
     *  3. a text track nothing refers to. It may just as well hold lyrics or subtitles, so it only
     *     beats `chpl` when that list sits at the single-byte count cap and the track is longer.
     */
    fun select(): Selection {
        val nero = movie.neroChapters
        val (referenced, unreferenced) = textTracksByReference()

        val named = firstUsable(referenced)
        if (named != null && (named.complete || nero.isEmpty())) {
            return Selection(named.chapters, ChapterSource.TEXT_TRACK)
        }
        if (nero.isNotEmpty() && nero.size != CHPL_BYTE_COUNT_CAP) {
            return Selection(nero, ChapterSource.NERO_CHPL)
        }
        val unnamed = firstUsable(unreferenced)
        if (unnamed != null && (nero.isEmpty() || (unnamed.complete && unnamed.chapters.size > nero.size))) {
            return Selection(unnamed.chapters, ChapterSource.TEXT_TRACK)
        }
        return Selection(nero, if (nero.isEmpty()) ChapterSource.NONE else ChapterSource.NERO_CHPL)
    }

    /** Text tracks named by a chapter reference, those named by audio tracks first, and the rest. */
    private fun textTracksByReference(): Pair<List<Track>, List<Track>> {
        val texts = movie.tracks.filter { it.isText && it.sampleTable != null }
        val textById = texts.associateBy { it.id }
        val named = movie.tracks.sortedByDescending { it.isAudio }
            .flatMap { it.chapterTrackIds }
            .distinct()
            .mapNotNull { textById[it] }
        return named to (texts - named.toSet())
    }

    private fun firstUsable(tracks: List<Track>): TextTrackChapters? =
        tracks.take(MAX_CANDIDATE_TRACKS).firstNotNullOfOrNull { track -> optionalPart { textTracks.read(track) } }

    private companion object {
        /** Longest list the single-byte `chpl` count can describe. */
        const val CHPL_BYTE_COUNT_CAP = 255

        /** Bounds the reading done for a file with many broken text tracks. */
        const val MAX_CANDIDATE_TRACKS = 4
    }
}

/**
 * Orders [raw] and derives indices, fallback titles and end times. Markers at or past the end of
 * the book are dropped, unless that would leave none: then the first one covers the whole book.
 * An inexact [duration] drops nothing.
 */
internal fun finalizeChapters(raw: List<RawChapter>, duration: BookDuration): List<M4bChapter> {
    val sorted = raw.sortedBy { it.startMs }
    val playable = when {
        !duration.exact -> sorted
        else -> sorted.filter { it.startMs < duration.ms }
            .ifEmpty { sorted.take(1).map { RawChapter(it.title, startMs = 0) } }
    }
    return playable.mapIndexed { i, chapter ->
        val end = playable.getOrNull(i + 1)?.startMs ?: maxOf(duration.ms, chapter.startMs)
        M4bChapter(i, chapter.title.ifBlank { "Chapter ${i + 1}" }, chapter.startMs, end)
    }
}
