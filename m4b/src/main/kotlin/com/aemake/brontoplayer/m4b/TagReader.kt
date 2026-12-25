package com.aemake.brontoplayer.m4b

/** iTunes-style tags of a book. */
internal data class Tags(
    val title: String? = null,
    val artist: String? = null,
    val albumArtist: String? = null,
    val album: String? = null,
    /** `©nrt`, the dedicated narrator atom that Audible writes. */
    val narratorAtom: String? = null,
    /** Freeform `----` tag named NARRATOR. */
    val narratorFreeform: String? = null,
    /** `©wrt`; most audiobook tools store the narrator here. */
    val composer: String? = null,
    val cover: M4bCoverArt? = null,
) {
    val narrator: String? get() = narratorAtom ?: narratorFreeform ?: composer

    /** These tags, with gaps filled from [other]. */
    fun orElse(other: Tags) = Tags(
        title = title ?: other.title,
        artist = artist ?: other.artist,
        albumArtist = albumArtist ?: other.albumArtist,
        album = album ?: other.album,
        narratorAtom = narratorAtom ?: other.narratorAtom,
        narratorFreeform = narratorFreeform ?: other.narratorFreeform,
        composer = composer ?: other.composer,
        cover = cover ?: other.cover,
    )
}

/** Reads `meta`/`ilst`. A damaged tag is skipped; the others are kept. */
internal class TagReader(private val boxes: BoxReader) {

    fun read(meta: Box): Tags {
        var tags = Tags()
        for (list in boxes.children(meta, skip = metaHeaderBytes(meta)).filter { it.type == "ilst" }) {
            for (tag in boxes.children(list)) {
                tags = optionalPart { tags.with(tag) } ?: tags
            }
        }
        return tags
    }

    /**
     * `meta` has a 4-byte version/flags field in ISO files but not in QuickTime ones. Its first
     * child is `hdlr`, whose position tells them apart.
     */
    private fun metaHeaderBytes(meta: Box): Int {
        val quickTime = meta.payloadSize >= 8 && boxes.payload(meta, 8, 8).fourCc(4) == "hdlr"
        return if (quickTime) 0 else 4
    }

    private fun Tags.with(tag: Box): Tags = when (tag.type) {
        "©nam" -> copy(title = readText(tag) ?: title)
        "©ART" -> copy(artist = readText(tag) ?: artist)
        "aART" -> copy(albumArtist = readText(tag) ?: albumArtist)
        "©alb" -> copy(album = readText(tag) ?: album)
        "©nrt" -> copy(narratorAtom = readText(tag) ?: narratorAtom)
        "©wrt" -> copy(composer = readText(tag) ?: composer)
        "----" -> if (isNarrator(tag)) copy(narratorFreeform = readText(tag) ?: narratorFreeform) else this
        "covr" -> copy(cover = cover ?: readCover(tag))
        else -> this
    }

    private fun isNarrator(freeform: Box): Boolean {
        val name = boxes.children(freeform).firstOrNull { it.type == "name" } ?: return false
        val bytes = boxes.payload(name, minBytes = 4, maxBytes = MAX_NAME_BYTES)
        return bytes.decode(4, bytes.size - 4, Charsets.UTF_8).equals("NARRATOR", ignoreCase = true)
    }

    /** Value of the tag's first `data` atom: u32 type, u32 locale, then UTF-8 text. */
    private fun readText(tag: Box): String? {
        val data = boxes.children(tag).firstOrNull { it.type == "data" } ?: return null
        val bytes = boxes.payload(data, DATA_HEADER_BYTES, DATA_HEADER_BYTES + MAX_TEXT_BYTES)
        return bytes.decode(DATA_HEADER_BYTES, bytes.size - DATA_HEADER_BYTES, Charsets.UTF_8).ifBlank { null }
    }

    /** First image in the tag that is neither empty nor larger than [MAX_COVER_BYTES]. */
    private fun readCover(tag: Box): M4bCoverArt? {
        val data = boxes.children(tag).firstOrNull {
            it.type == "data" && it.payloadSize - DATA_HEADER_BYTES in 1..MAX_COVER_BYTES
        } ?: return null
        val type = boxes.payload(data, DATA_HEADER_BYTES, DATA_HEADER_BYTES).u32(0)
        val imageBytes = (data.payloadSize - DATA_HEADER_BYTES).toInt()
        val image = boxes.source.readBytes(data.payloadStart + DATA_HEADER_BYTES, imageBytes)
        return M4bCoverArt(image, imageMimeType(type, image))
    }

    private fun imageMimeType(type: Long, image: ByteArray): String = when {
        type == JPEG_TYPE -> "image/jpeg"
        type == PNG_TYPE || image.startsWithPngSignature() -> "image/png"
        else -> "image/jpeg"
    }

    private fun ByteArray.startsWithPngSignature() = size >= 8 && u32(0) == 0x89504E47L

    private companion object {
        const val DATA_HEADER_BYTES = 8
        const val MAX_NAME_BYTES = 256
        const val MAX_TEXT_BYTES = 64 * 1024
        const val MAX_COVER_BYTES = 32L * 1024 * 1024
        const val JPEG_TYPE = 13L
        const val PNG_TYPE = 14L
    }
}
