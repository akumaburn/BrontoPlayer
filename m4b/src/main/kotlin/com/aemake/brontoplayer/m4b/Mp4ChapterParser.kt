package com.aemake.brontoplayer.m4b

import java.io.File

/**
 * Extracts chapters and metadata from an MP4/M4B/M4A audiobook.
 *
 * ## Chapters beyond 255
 * Two chapter representations exist in the MP4 world:
 *
 *  1. **Chapter text track** (QuickTime / Apple): a dedicated `text` track whose
 *     samples are the chapter titles, referenced from the audio track via
 *     `tref`/`chap`. Its sample counts are 32-bit.
 *  2. **Nero `chpl`**: a single box under `udta`. Common writers such as ffmpeg use a
 *     single-byte chapter count and stop at 255 chapters; the mp4v2 layout has a 32-bit
 *     count and does not.
 *
 * A referenced text track is preferred, so a list cut off at 255 never hides the full one.
 * [ChapterResolver] has the complete order of preference.
 *
 * ## Resource use
 * The box tree is walked in the file and only the parts needed are loaded, each with a size
 * limit. Memory use and running time stay bounded whatever sizes and counts a file declares.
 */
object Mp4ChapterParser {

    /**
     * @throws Mp4ParseException if [file] is not an MP4 container with an audio track.
     * @throws java.io.IOException if reading fails.
     */
    fun parse(file: File): M4bMetadata = RandomAccessFileSource(file).use { parse(it) }

    /**
     * Parses [source], which stays open.
     *
     * @throws Mp4ParseException if [source] is not an MP4 container with an audio track.
     * @throws java.io.IOException if reading fails.
     */
    fun parse(source: SeekableSource): M4bMetadata {
        val boxes = BoxReader(source)
        val moov = findMoov(boxes)
        val movie = MovieReader(boxes).read(moov)
        if (movie.audioTrack == null) throw Mp4ParseException("No audio track found in this MP4 file")

        // Chapters first: scanning a long fragmented file for its duration may use up the box limit.
        val selection = ChapterResolver(boxes, movie).select()
        val duration = DurationResolver(boxes, movie).resolve(moov.end)
        val chapters = finalizeChapters(selection.chapters, duration)
        val tags = movie.tags
        return M4bMetadata(
            title = tags.title ?: tags.album,
            author = tags.artist ?: tags.albumArtist,
            narrator = tags.narrator,
            album = tags.album,
            durationMs = if (duration.ms > 0) maxOf(duration.ms, chapters.lastOrNull()?.startMs ?: 0L) else 0L,
            chapters = chapters,
            coverArt = tags.cover,
            chapterSource = selection.source,
        )
    }

    private fun findMoov(boxes: BoxReader): Box {
        val moov = boxes.topLevel().firstOrNull { it.type == "moov" }
            ?: throw Mp4ParseException("Not an MP4/M4B file: no 'moov' box found")
        if (!boxes.fits(moov)) throw Mp4ParseException("The file is truncated: its 'moov' box is incomplete")
        return moov
    }
}
