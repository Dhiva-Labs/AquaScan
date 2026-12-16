package com.dhivalabs.aquascan.core.ocr

import com.dhivalabs.aquascan.core.NativeScanEngine
import com.dhivalabs.aquascan.core.PageSize
import com.dhivalabs.aquascan.core.ScanImage
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * End-to-end OCR with real PP-OCR models: renders text with a system font,
 * reads it back and checks the character error rate. Runs when the models
 * are present (CI fetches them; see scripts/fetch-ocr-models.py), else skips.
 */
class OcrModelTest {
    private val modelDir = File(System.getProperty("aquascan.ocrModels") ?: "../androidApp/src/main/assets/ocr")
    private val outDir = File(System.getProperty("aquascan.testOutput") ?: "build/test-output").apply { mkdirs() }
    private val engine = NativeScanEngine()

    private val samples = mapOf(
        "en" to listOf("Engineering Mathematics III", "Unit 2: Laplace transforms, page 47", "Submit the record by 15 March 2027"),
        "ta" to listOf("தமிழ் ஒரு செம்மொழி", "பொறியியல் கணிதம்", "மாணவர்கள் பதிவேடு"),
        "hi" to listOf("भारत एक विशाल देश है", "इंजीनियरिंग गणित", "छात्रों के लिए नोट्स"),
    )

    private val fontFiles = mapOf(
        "en" to listOf("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf"),
        "ta" to listOf("/usr/share/fonts/truetype/noto/NotoSansTamil-Regular.ttf", "/usr/share/fonts/truetype/freefont/FreeSerif.ttf"),
        "hi" to listOf("/usr/share/fonts/truetype/noto/NotoSansDevanagari-Regular.ttf", "/usr/share/fonts/truetype/freefont/FreeSans.ttf"),
    )

    private val maxCer = mapOf("en" to 0.08, "ta" to 0.25, "hi" to 0.25)

    @Test fun english() = check("en")

    @Test
    fun pageOrientation() {
        val file = File(modelDir, "orient.onnx")
        val font = fontFiles.getValue("en").map(::File).firstOrNull { it.exists() }
        if (!file.exists() || font == null) {
            println("SKIP orient: no model or font")
            return
        }
        // A page of text, like a scanned A4 sheet.
        val lines = (1..22).map { "Line $it: the quick brown fox jumps over the lazy dog, 2027." }
        val page = render(lines, Font.createFont(Font.TRUETYPE_FONT, font).deriveFont(34f), width = 1240, lineGap = 70)
        OnnxOcrModel.load(file.path).use { model ->
            for (bgr in listOf(true, false)) {
                val po = PageOrientation(model, bgr = bgr)
                for (k in 0..3) {
                    val (cls, p) = po.classify(engine.rotate(page, k))
                    println("orient bgr=$bgr turned=${k * 90} class=$cls p=${"%.2f".format(p)}")
                }
            }
            val po = PageOrientation(model)
            for (k in 0..3) {
                val fix = po.correction(engine.rotate(page, k))
                assertTrue((k + fix) % 4 == 0, "page turned ${k * 90} deg clockwise: correction $fix quarter turns")
            }
        }
    }
    @Test fun tamil() = check("ta")
    @Test fun hindi() = check("hi")

    private fun check(lang: String) {
        val det = File(modelDir, "det.onnx")
        val rec = File(modelDir, "$lang.onnx")
        val dict = File(modelDir, "$lang.txt")
        if (!det.exists() || !rec.exists() || !dict.exists()) {
            println("SKIP $lang OCR: no models in ${modelDir.absolutePath}")
            return
        }
        val fontFile = fontFiles.getValue(lang).map(::File).firstOrNull { it.exists() }
        if (fontFile == null) {
            println("SKIP $lang OCR: no font")
            return
        }
        val lines = samples.getValue(lang)
        val page = render(lines, Font.createFont(Font.TRUETYPE_FONT, fontFile).deriveFont(40f))

        OnnxOcrModel.load(det.path).use { d ->
            OnnxOcrModel.load(rec.path).use { r ->
                val reader = TextReader(engine, TextDetector(d), TextRecognizer(r, TextRecognizer.parseCharset(dict.readText())))
                val t0 = System.nanoTime()
                val result = reader.read(page)
                val ms = (System.nanoTime() - t0) / 1_000_000
                val got = result.rows().map { row -> row.joinToString(" ") { it.text } }
                println("$lang OCR in $ms ms:\n" + got.joinToString("\n") { "  $it" })
                val expected = lines.joinToString("\n")
                val cer = editDistance(expected, got.joinToString("\n")).toDouble() / expected.length
                println("$lang character error rate: ${"%.3f".format(cer)}")
                assertTrue(cer <= maxCer.getValue(lang), "$lang CER $cer too high")

                // Searchable PDF: the text layer must round-trip through the writer.
                engine.openPdf(File(outDir, "ocr-$lang.pdf").path, "OCR $lang").use { pdf ->
                    pdf.addPage(page, PageSize.fromImage(150f), result.toTextBoxes())
                }
            }
        }
    }

    private fun render(lines: List<String>, font: Font, width: Int = 1400, lineGap: Int = 90): ScanImage {
        val w = width
        val h = 120 + lines.size * lineGap
        val img = BufferedImage(w, h, BufferedImage.TYPE_3BYTE_BGR)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.color = Color(248, 247, 243)
        g.fillRect(0, 0, w, h)
        g.color = Color(25, 25, 30)
        g.font = font
        lines.forEachIndexed { i, s -> g.drawString(s, 80, 100 + i * lineGap) }
        g.dispose()
        val px = ByteArray(w * h * 3)
        for (y in 0 until h) for (x in 0 until w) {
            val rgb = img.getRGB(x, y)
            val o = (y * w + x) * 3
            px[o] = (rgb shr 16).toByte(); px[o + 1] = (rgb shr 8).toByte(); px[o + 2] = rgb.toByte()
        }
        return ScanImage(w, h, 3, px)
    }

    private fun editDistance(a: String, b: String): Int {
        val x = a.codePoints().toArray()
        val y = b.codePoints().toArray()
        var prev = IntArray(y.size + 1) { it }
        for (i in 1..x.size) {
            val cur = IntArray(y.size + 1)
            cur[0] = i
            for (j in 1..y.size) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (x[i - 1] == y[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return prev[y.size]
    }
}
