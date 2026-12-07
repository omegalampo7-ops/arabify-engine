package com.omega.arabify

import android.content.ContentValues
import android.content.Context
import android.os.ParcelFileDescriptor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.provider.MediaStore
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry

/**
 * Shared pixel-level proof that an Arabized game VISIBLY renders shaped
 * Arabic on screen. The caller supplies the deterministic pseudo word the
 * pipeline wrote into every translated label and the typefaces the game's
 * text stack rasterizes with (merged font, or the system font for games that
 * build fonts from Android at runtime). The check polls screenshots of the
 * running game, detects text-line bands by y-projection of bright pixels, and
 * template-matches each band against an in-test Canvas render of the shaped
 * word. Frames and stats go to Downloads/ARABIFY and from there into the
 * private workflow artifact only (repo privacy rule).
 */
internal object ArabicVisualRenderCheck {

    data class LineMatch(val top: Int, val height: Int, val f1: Double, val fontIndex: Int)
    private data class Band(val top: Int, val bottom: Int)

    data class Outcome(
        val report: String,
        val matchedLines: Int,
        val framesTried: Int,
        val foregroundVerified: Boolean,
    )

    internal data class ForegroundPackages(
        val activity: String?,
        val focusedWindow: String?,
        val accessibilityRoot: String? = null,
    )

    private val RESUMED_ACTIVITY_PACKAGE = Regex(
        """(?:topResumedActivity|mResumedActivity|ResumedActivity)\s*[:=].*?\bu\d+\s+([A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)*)/"""
    )
    private val FOCUSED_WINDOW_PACKAGE = Regex(
        """(?:mCurrentFocus=Window\{|mFocusedWindow=Window\{|mFocusedApp=(?:AppWindowToken|ActivityRecord)\{)[^}]*?\bu\d+\s+([A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)*)/"""
    )

    internal fun foregroundPackagesFromDumps(
        activityDump: String,
        windowDump: String,
    ): ForegroundPackages = ForegroundPackages(
        activity = RESUMED_ACTIVITY_PACKAGE.find(activityDump)?.groupValues?.get(1),
        focusedWindow = FOCUSED_WINDOW_PACKAGE.find(windowDump)?.groupValues?.get(1),
    )

    internal fun isExpectedForeground(
        expectedPackageName: String,
        foreground: ForegroundPackages,
    ): Boolean = expectedPackageName.isNotBlank() &&
        foreground.activity == expectedPackageName &&
        // A missing focus owner is not evidence that the game owns the screen.
        // This deliberately fails closed: system immersive-mode dialogs and
        // other overlays can leave the game top-resumed underneath them.
        foreground.focusedWindow == expectedPackageName &&
        // UiAutomation can expose a system-owned accessibility root even when
        // WindowManager's focus dump is incomplete; never accept that overlay.
        (foreground.accessibilityRoot == null || foreground.accessibilityRoot == expectedPackageName)

    private fun shellOutput(
        instrumentation: android.app.Instrumentation,
        command: String,
    ): String {
        val descriptor = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
    }

    private fun readForegroundPackages(
        instrumentation: android.app.Instrumentation,
    ): ForegroundPackages {
        val activityDump = runCatching {
            shellOutput(instrumentation, "dumpsys activity activities")
        }.getOrDefault("")
        // The top-level WindowManager dump carries the current focus owner;
        // the "windows" subcommand may omit it on some Android 15 images.
        val windowDump = runCatching {
            shellOutput(instrumentation, "dumpsys window")
        }.getOrDefault("")
        val parsed = foregroundPackagesFromDumps(activityDump, windowDump)
        val accessibilityRoot = runCatching {
            instrumentation.uiAutomation.rootInActiveWindow?.let { root ->
                try {
                    root.packageName?.toString()
                } finally {
                    root.recycle()
                }
            }
        }.getOrNull()
        return parsed.copy(
            focusedWindow = parsed.focusedWindow ?: accessibilityRoot,
            accessibilityRoot = accessibilityRoot,
        )
    }

    fun run(
        context: Context,
        instrumentation: android.app.Instrumentation,
        templateWord: String,
        typefaces: List<Typeface>,
        reportPrefix: String,
        expectedPackageName: String,
        minMatchedLines: Int,
        minF1: Double,
        maxFrames: Int = 24,
    ): Outcome {
        require(expectedPackageName.isNotBlank()) { "expected game package must not be blank" }
        val shapedTemplate = ArabicShaper.toVisual(templateWord)
        require(shapedTemplate.any { it.code in 0xFE70..0xFEFF }) {
            "template word must shape to presentation forms, got: $shapedTemplate"
        }

        var bestFrame: Bitmap? = null
        var bestMatches = emptyList<LineMatch>()
        var diagFrame: Bitmap? = null
        var diagBands = -1
        var framesTried = 0
        var foregroundMatchedFrames = 0
        var foregroundRejectedFrames = 0
        var lastForegroundActivity: String? = null
        var lastFocusedWindow: String? = null
        var bandsSeenMax = 0
        var maxRowInkSeen = 0
        var maxInkPctSeen = 0.0
        var lastPolarity = "bright"
        var lastHistogram = ""
        var lastMaskBands = ""

        for (attempt in 1..maxFrames) {
            val foreground = readForegroundPackages(instrumentation)
            lastForegroundActivity = foreground.activity
            lastFocusedWindow = foreground.focusedWindow
            if (!isExpectedForeground(expectedPackageName, foreground)) {
                foregroundRejectedFrames++
                Thread.sleep(2_500)
                continue
            }
            foregroundMatchedFrames++
            val shot = instrumentation.uiAutomation.takeScreenshot()
            if (shot != null) {
                framesTried++
                val analysis = analyzeFrame(shot, typefaces, shapedTemplate, minF1)
                val matches = analysis.matches
                bandsSeenMax = maxOf(bandsSeenMax, analysis.bands)
                maxRowInkSeen = maxOf(maxRowInkSeen, analysis.maxRowInk)
                maxInkPctSeen = maxOf(maxInkPctSeen, analysis.inkPct)
                lastPolarity = analysis.polarity
                lastHistogram = analysis.histogram
                lastMaskBands = analysis.maskBands
                if (analysis.bands > diagBands && shot !== bestFrame) {
                    diagFrame?.recycle()
                    diagFrame = shot.copy(shot.config ?: Bitmap.Config.ARGB_8888, false)
                    diagBands = analysis.bands
                }
                if (matches.size > bestMatches.size ||
                    (matches.size == bestMatches.size && matches.sumOf { it.f1 } > bestMatches.sumOf { it.f1 })
                ) {
                    bestFrame?.recycle()
                    bestFrame = shot
                    bestMatches = matches
                } else {
                    shot.recycle()
                }
                if (bestMatches.size >= minMatchedLines) break
            }
            Thread.sleep(2_500)
        }

        val frameForMap = bestFrame ?: diagFrame
        val report = buildString {
            appendLine("expectedPackage=" + expectedPackageName +
                " foregroundActivity=" + (lastForegroundActivity ?: "<unknown>") +
                " focusedWindow=" + (lastFocusedWindow ?: "<unknown>") +
                " foregroundMatchedFrames=" + foregroundMatchedFrames +
                " foregroundRejectedFrames=" + foregroundRejectedFrames +
                " framesTried=" + framesTried +
                " textBandsSeen=" + bandsSeenMax +
                " linesMatched=" + bestMatches.size +
                " polarity=" + lastPolarity +
                " maxRowInk=" + maxRowInkSeen +
                " inkPct=" + String.format(java.util.Locale.US, "%.4f", maxInkPctSeen))
            if (lastHistogram.isNotEmpty()) appendLine(lastHistogram)
            if (lastMaskBands.isNotEmpty()) appendLine(lastMaskBands)
            bestMatches.take(8).forEach {
                appendLine("line y=${it.top} h=${it.height} f1=${String.format(java.util.Locale.US, "%.2f", it.f1)} fontIndex=${it.fontIndex}")
            }
            frameForMap?.let { append(asciiLuminanceMap(it)) }
        }
        Log.i("ArabicVisualCheck", report)

        // On a total match failure there is no best frame; publish the
        // highest-band diagnostic frame so the artifact always carries what
        // the camera actually saw.
        (bestFrame ?: diagFrame)?.let {
            publish(context, it, "$reportPrefix-visual-frame.png", "image/png") { bitmap, stream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
        }
        bestFrame?.recycle()
        diagFrame?.recycle()
        publishText(context, report, "$reportPrefix-visual-report.txt")
        return Outcome(report, bestMatches.size, framesTried, foregroundMatchedFrames > 0)
    }

    fun renderTypefaceFromAsset(context: Context, assetPath: String, cacheName: String): Typeface {
        val file = java.io.File(context.cacheDir, cacheName)
        context.assets.open(assetPath).use { input -> file.outputStream().use { input.copyTo(it) } }
        require(file.isFile && file.length() > 0L) { "font asset missing: $assetPath" }
        return Typeface.createFromFile(file)
    }

    data class FrameAnalysis(
        val matches: List<LineMatch>,
        val bands: Int,
        val maxRowInk: Int,
        val inkPct: Double,
        val polarity: String,
        val histogram: String = "",
        val maskBands: String = "",
    )

    /**
     * Returns matched lines plus detection diagnostics. Menus come in both
     * polarities (Pixel Wheels: bright text on a dark background; Unciv: dark
     * text on a light background) and at unknown contrast, so the frame is
     * binarized four ways: fixed bright (>=130), fixed dark (<=110), and an
     * Otsu-split pair (T+25 / T-25) that catches mid-gray text the fixed
     * thresholds miss. The mask that yields more text-line bands wins; the
     * template is an alpha-mask glyph shape, so it matches any ink polarity
     * unchanged. The luminance histogram and all four band counts are
     * reported so a bands=0 failure is diagnosable without the artifact.
     */
    internal fun analyzeFrame(
        frame: Bitmap,
        typefaces: List<Typeface>,
        shapedTemplate: String,
        minF1: Double,
    ): FrameAnalysis {
        val width = frame.width
        val height = frame.height
        val pixels = IntArray(width * height)
        frame.getPixels(pixels, 0, width, 0, 0, width, height)

        val lums = IntArray(width * height)
        val hist = IntArray(256)
        for (i in pixels.indices) {
            val c = pixels[i]
            val lum = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
            lums[i] = lum
            hist[lum]++
        }
        val (otsuT, otsuDarkMean, otsuBrightMean) = otsuThreshold(hist)
        // Fixed margins around the Otsu split fail when the classes are far
        // apart (T lands at a class edge); anchor the adaptive masks near the
        // class MEANS instead, with a floor for near-uniform frames.
        val otsuMargin = maxOf(15, ((otsuBrightMean - otsuDarkMean) * 0.25).toInt())

        val brightFixed = maskOf(lums) { it >= 130 }
        val darkFixed = maskOf(lums) { it <= 110 }
        val brightOtsu = maskOf(lums) { it >= otsuBrightMean - otsuMargin }
        val darkOtsu = maskOf(lums) { it <= otsuDarkMean + otsuMargin }

        val candidates = listOf(
            "bright" to detectBands(brightFixed, width, height),
            "dark" to detectBands(darkFixed, width, height),
            "brightOtsu" to detectBands(brightOtsu, width, height),
            "darkOtsu" to detectBands(darkOtsu, width, height),
        )
        // maxByOrNull keeps the FIRST maximum (fixed masks preferred on ties).
        val chosen = candidates.indices.maxByOrNull { candidates[it].second.first.size } ?: 0
        val polarity = candidates[chosen].first
        val (bands, maxRowInk) = candidates[chosen].second
        val ink = when (polarity) {
            "bright" -> brightFixed
            "dark" -> darkFixed
            "brightOtsu" -> brightOtsu
            else -> darkOtsu
        }
        var inkTotal = 0L
        for (v in ink) if (v) inkTotal++
        val inkPct = inkTotal.toDouble() / (width.toDouble() * height)

        val histogram = buildString {
            append("hist16=")
            for (b in 0 until 16) {
                var n = 0
                for (l in b * 16 until b * 16 + 16) n += hist[l]
                if (b > 0) append(',')
                append(n)
            }
        }
        val maskBands = "bandsByMask bright=${candidates[0].second.first.size} dark=${candidates[1].second.first.size} brightOtsu=${candidates[2].second.first.size} darkOtsu=${candidates[3].second.first.size} otsuT=$otsuT darkMean=${otsuDarkMean.toInt()} brightMean=${otsuBrightMean.toInt()}"

        val matches = mutableListOf<LineMatch>()
        for (band in bands) {
            val bandHeight = band.bottom - band.top
            var left = width
            var right = 0
            for (row in band.top until band.bottom) {
                val base = row * width
                for (x in 0 until width) {
                    if (ink[base + x]) {
                        if (x < left) left = x
                        if (x > right) right = x
                    }
                }
            }
            if (right - left < 60) continue
            var best: LineMatch? = null
            typefaces.forEachIndexed { fontIndex, typeface ->
                for (scale in listOf(1.0, 1.2, 0.85)) {
                    val template = renderTemplate(shapedTemplate, typeface, bandHeight, scale)
                    val f1 = slideMatch(ink, width, left, right, band.top, band.bottom, template)
                    if (best == null || f1 > best!!.f1) best = LineMatch(band.top, bandHeight, f1, fontIndex)
                }
            }
            if (best != null && best!!.f1 >= minF1) matches.add(best!!)
        }
        return FrameAnalysis(matches, bands.size, maxRowInk, inkPct, polarity, histogram, maskBands)
    }

    private fun maskOf(lums: IntArray, pred: (Int) -> Boolean): BooleanArray {
        val mask = BooleanArray(lums.size)
        for (i in lums.indices) mask[i] = pred(lums[i])
        return mask
    }

    /**
     * Between-class-variance threshold over a 256-bin luminance histogram.
     * Returns the split plus the dark/bright class means at that split.
     */
    internal fun otsuThreshold(hist: IntArray): Triple<Int, Double, Double> {
        var total = 0L
        var sum = 0.0
        for (i in 0 until 256) {
            total += hist[i]
            sum += i.toDouble() * hist[i]
        }
        if (total == 0L) return Triple(128, 0.0, 255.0)
        var sumB = 0.0
        var wB = 0L
        var best = -1.0
        var bestT = 128
        var bestMB = 0.0
        var bestMF = 255.0
        for (t in 0 until 256) {
            wB += hist[t]
            if (wB == 0L) continue
            val wF = total - wB
            if (wF == 0L) break
            sumB += t.toDouble() * hist[t]
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (between > best) {
                best = between
                bestT = t
                bestMB = mB
                bestMF = mF
            }
        }
        return Triple(bestT, bestMB, bestMF)
    }

    /**
     * Compact luminance map of a frame (64x20 block averages, tagged rows so
     * the map survives annotation newline flattening). Lets a bands=0 report
     * be read as an image without opening the private artifact.
     */
    internal fun asciiLuminanceMap(frame: Bitmap): String {
        val cols = 64
        val rows = 20
        val ramp = " .:-=+*#8@"
        val scaled = Bitmap.createScaledBitmap(frame, cols, rows, true)
        val out = StringBuilder()
        for (y in 0 until rows) {
            out.append("A").append(y).append(' ')
            for (x in 0 until cols) {
                val c = scaled.getPixel(x, y)
                val lum = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
                out.append(ramp[(lum * (ramp.length - 1)) / 255])
            }
            out.append('\n')
        }
        scaled.recycle()
        return out.toString()
    }

    /**
     * Text-line detection from the y-axis projection of ink TRANSITIONS.
     * Raw ink counts fail on textured screens (a map, a wallpaper): large
     * bright or dark regions merge into screen-spanning "bands" that the
     * height filter rejects, swallowing the text inside them. Text rows
     * instead have MANY ink/non-ink flips along x (glyph strokes); solid
     * regions and smooth terrain have almost none. Returns the detected
     * bands to the max raw row ink count (diagnostic only).
     */
    private fun detectBands(mask: BooleanArray, width: Int, height: Int): Pair<List<Band>, Int> {
        val rowTransitions = IntArray(height)
        val rowCounts = IntArray(height)
        for (y in 0 until height) {
            var transitions = 0
            var count = 0
            val base = y * width
            var prev = mask[base]
            if (prev) count++
            for (x in 1 until width) {
                val v = mask[base + x]
                if (v) count++
                if (v != prev) transitions++
                prev = v
            }
            rowTransitions[y] = transitions
            rowCounts[y] = count
        }
        var maxRow = 0
        for (c in rowCounts) maxRow = maxOf(maxRow, c)
        // Runs of text-dense rows, merged across small dips (glyph ascender
        // gaps), then height-filtered. The density threshold adapts to the
        // frame (P90 of row transitions, floor 8): on clean menus the fixed
        // floor applies; on textured screens (map terrain) the terrain's own
        // density raises the bar so it cannot link the whole screen into one
        // rejected giant run. If P90 still saturates everything, retry at P97.
        // The densest bands go first and the count is capped: busy terrain
        // may form false bands, and template matching must stay under the
        // 2.5s frame polling budget.
        val sorted = rowTransitions.sortedArray()
        val p90 = sorted[(height * 90) / 100]
        val p97 = sorted[(height * 97) / 100]
        val threshold = maxOf(8, p90)
        var bands = buildRuns(rowTransitions, height, threshold)
        if (bands.isEmpty() && p97 > threshold) bands = buildRuns(rowTransitions, height, p97)
        if (bands.size > 40) {
            val avg = bands.map { band ->
                var sum = 0
                for (row in band.top until band.bottom) sum += rowTransitions[row]
                sum.toDouble() / (band.bottom - band.top)
            }
            val order = bands.indices.sortedByDescending { avg[it] }.take(40).sorted()
            bands = order.map { bands[it] }
        }
        return bands to maxRow
    }

    private fun buildRuns(rowTransitions: IntArray, height: Int, threshold: Int): List<Band> {
        val bands = mutableListOf<Band>()
        var y = 0
        while (y < height) {
            if (rowTransitions[y] >= threshold) {
                var end = y
                var gap = 0
                while (end + 1 < height) {
                    if (rowTransitions[end + 1] >= threshold) {
                        end++
                        gap = 0
                    } else if (gap < 3 && end + 2 < height && rowTransitions[end + 2] >= threshold) {
                        end += 2
                        gap = 0
                    } else break
                }
                if (end - y + 1 in 10..160) bands.add(Band(y, end + 1))
                y = end + 1
            } else y++
        }
        return bands
    }

    /** Renders the shaped word in white with [typeface] and binarizes by alpha. */
    private fun renderTemplate(word: String, typeface: Typeface, targetHeight: Int, scale: Double): Array<BooleanArray> {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            color = Color.WHITE
            textSize = targetHeight * 1.4f
        }
        val textWidth = paint.measureText(word).toInt().coerceAtLeast(1)
        val metrics = paint.fontMetrics
        val textHeight = (metrics.descent - metrics.ascent).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(textWidth + 8, textHeight + 8, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawText(word, 4f, 4f - metrics.ascent, paint)
        val raw = Array(bitmap.height) { row ->
            BooleanArray(bitmap.width) { col -> Color.alpha(bitmap.getPixel(col, row)) >= 100 }
        }
        bitmap.recycle()
        return scaleMask(raw, (targetHeight * scale).toInt().coerceAtLeast(6))
    }

    private fun scaleMask(mask: Array<BooleanArray>, targetHeight: Int): Array<BooleanArray> {
        val srcH = mask.size
        val srcW = mask[0].size
        val targetWidth = (srcW.toLong() * targetHeight / srcH).toInt().coerceAtLeast(4)
        return Array(targetHeight) { row ->
            val srcRow = row.toLong() * srcH / targetHeight
            BooleanArray(targetWidth) { col -> mask[srcRow.toInt()][(col.toLong() * srcW / targetWidth).toInt()] }
        }
    }

    /**
     * Slides the template along the line box and returns the best binary F1
     * (bright-pixel precision/recall). Coarse 3px steps keep it cheap on the
     * emulator CPU.
     */
    private fun slideMatch(
        bright: BooleanArray,
        width: Int,
        left: Int,
        right: Int,
        top: Int,
        bottom: Int,
        template: Array<BooleanArray>,
    ): Double {
        val tH = template.size
        val tW = template[0].size
        var templateOn = 0
        for (row in template) for (v in row) if (v) templateOn++
        if (templateOn == 0) return 0.0

        val centerY = (top + bottom) / 2
        var best = 0.0
        val dxRange = (left - tW / 3)..(right - tW / 2) step 3
        for (dy in -3..3) {
            val startY = centerY - tH / 2 + dy
            if (startY < 0 || startY + tH > bottom + tH / 2) continue
            for (startX in dxRange) {
                if (startX < 0 || startX + tW > width) continue
                var tp = 0
                var fp = 0
                for (ty in 0 until tH) {
                    val fy = startY + ty
                    if (fy < 0 || fy >= bright.size / width) continue
                    val base = fy * width
                    val tRow = template[ty]
                    for (tx in 0 until tW) {
                        if (!tRow[tx]) continue
                        if (bright[base + startX + tx]) tp++ else fp++
                    }
                }
                val precision = tp.toDouble() / (tp + fp)
                val recall = tp.toDouble() / templateOn
                val f1 = if (precision + recall > 0) 2 * precision * recall / (precision + recall) else 0.0
                if (f1 > best) best = f1
            }
        }
        return best
    }

    private fun publish(
        context: Context,
        payload: Bitmap,
        name: String,
        mime: String,
        write: (Bitmap, java.io.OutputStream) -> Unit,
    ) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/ARABIFY")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create Downloads entry for $name")
        try {
            context.contentResolver.openOutputStream(uri)?.use { stream -> write(payload, stream) }
                ?: error("Could not open Downloads output for $name")
            val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            context.contentResolver.update(uri, ready, null, null)
        } catch (error: Throwable) {
            context.contentResolver.delete(uri, null, null)
            throw error
        }
    }

    private fun publishText(context: Context, text: String, name: String) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/ARABIFY")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create Downloads entry for $name")
        try {
            context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                ?: error("Could not open Downloads output for $name")
            val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            context.contentResolver.update(uri, ready, null, null)
        } catch (error: Throwable) {
            context.contentResolver.delete(uri, null, null)
            throw error
        }
    }
}
