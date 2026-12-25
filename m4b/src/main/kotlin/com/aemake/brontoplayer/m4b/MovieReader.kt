package com.aemake.brontoplayer.m4b

/** What the `moov` box says about the book. Sample tables stay in the file until needed. */
internal class Movie(
    val header: TimeHeader?,
    val tracks: List<Track>,
    /** Present when the audio continues in `moof` fragments after `moov`. */
    val extends: Box?,
    val tags: Tags,
    val neroChapters: List<RawChapter>,
) {
    val audioTrack: Track? get() = tracks.firstOrNull { it.isAudio }
}

internal class Track(
    val id: Long?,
    val handler: String?,
    val header: TimeHeader?,
    val chapterTrackIds: List<Long>,
    val editShift: EditShift?,
    val sampleTable: Box?,
) {
    val isAudio: Boolean get() = handler == "soun"
    val isText: Boolean get() = handler == "text"
}

/** Reads the children of `moov`. Each part is read on its own, so damage to one leaves the others usable. */
internal class MovieReader(private val boxes: BoxReader) {

    fun read(moov: Box): Movie {
        var header: TimeHeader? = null
        var extends: Box? = null
        var tags = Tags()
        var neroChapters = emptyList<RawChapter>()
        val tracks = ArrayList<Track>()
        for (box in boxes.children(moov)) {
            when (box.type) {
                "mvhd" -> header = optionalPart { TimeHeader.read(boxes, box) } ?: header
                "trak" -> if (tracks.size < MAX_TRACKS) tracks.add(readTrack(box))
                "mvex" -> extends = box
                "udta" -> for (child in boxes.children(box)) {
                    when (child.type) {
                        "meta" -> tags = tags.orElse(TagReader(boxes).read(child))
                        "chpl" -> neroChapters = neroChapters.ifEmpty { readChpl(child) }
                    }
                }
            }
        }
        return Movie(header, tracks, extends, tags, neroChapters)
    }

    private fun readChpl(box: Box): List<RawChapter> =
        optionalPart { readNeroChapters(boxes, box) }.orEmpty()

    private fun readTrack(trak: Box): Track {
        var id: Long? = null
        var chapterTrackIds = emptyList<Long>()
        var editShift: EditShift? = null
        var media = Media()
        for (box in boxes.children(trak)) {
            when (box.type) {
                "tkhd" -> id = optionalPart { readTrackId(box) }
                "tref" -> chapterTrackIds = optionalPart { readChapterTrackIds(box) }.orEmpty()
                "edts" -> editShift = optionalPart { readEditShift(boxes, box) }
                "mdia" -> media = readMedia(box)
            }
        }
        return Track(id, media.handler, media.header, chapterTrackIds, editShift, media.sampleTable)
    }

    private fun readTrackId(tkhd: Box): Long {
        val bytes = boxes.payload(tkhd, minBytes = 16, maxBytes = 24)
        if (bytes.u8(0) != 1) return bytes.u32(12)
        if (bytes.size < 24) throw Mp4ParseException("Truncated 'tkhd' box")
        return bytes.u32(20)
    }

    private fun readChapterTrackIds(tref: Box): List<Long> {
        val chap = boxes.children(tref).firstOrNull { it.type == "chap" } ?: return emptyList()
        val bytes = boxes.payload(chap, minBytes = 0, maxBytes = MAX_CHAPTER_REFERENCES * 4)
        return List(bytes.size / 4) { bytes.u32(it * 4) }
    }

    private class Media(val handler: String? = null, val header: TimeHeader? = null, val sampleTable: Box? = null)

    private fun readMedia(mdia: Box): Media {
        var handler: String? = null
        var header: TimeHeader? = null
        var sampleTable: Box? = null
        for (box in boxes.children(mdia)) {
            when (box.type) {
                "mdhd" -> header = optionalPart { TimeHeader.read(boxes, box) }
                "hdlr" -> handler = optionalPart { boxes.payload(box, minBytes = 12, maxBytes = 12).fourCc(8) }
                "minf" -> sampleTable = boxes.children(box).firstOrNull { it.type == "stbl" }
            }
        }
        return Media(handler, header, sampleTable)
    }

    private companion object {
        const val MAX_TRACKS = 1024
        const val MAX_CHAPTER_REFERENCES = 64
    }
}
