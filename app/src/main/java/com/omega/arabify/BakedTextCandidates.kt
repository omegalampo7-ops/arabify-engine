package com.omega.arabify

/**
 * Text baked into images cannot be localized by a text pipeline: the words are pixels, and no amount of
 * string work reaches them. The failure this prevents is silence, where a run reports a finished
 * localization while the menu logos and tutorial banners are still in English.
 *
 * ARABIFY cannot tell from a file name whether a picture contains words, so this does not pretend to
 * detect baked text. It reports every image the package ships as a candidate that a human has to look at,
 * with a count and a sample, and the report says exactly that.
 */
object BakedTextCandidates {

    data class Report(val candidateCount: Int, val samples: List<String>) {
        val summary: String
            get() = if (candidateCount == 0) {
                "no image assets in this package"
            } else {
                "$candidateCount image assets need a human look for baked text: ${samples.joinToString(", ")}"
            }
    }

    private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "tga", "psd")

    fun isImageAsset(entryName: String): Boolean {
        val extension = entryName.substringAfterLast('.', "").lowercase()
        return extension in IMAGE_EXTENSIONS && !entryName.endsWith("/")
    }

    fun report(entryNames: List<String>, sampleLimit: Int = 5): Report {
        val images = entryNames.filter { isImageAsset(it) }
        return Report(images.size, images.take(sampleLimit))
    }
}
