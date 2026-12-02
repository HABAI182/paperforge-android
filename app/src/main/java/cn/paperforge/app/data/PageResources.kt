package cn.paperforge.app.data

import cn.paperforge.app.model.DewarpGrid
import cn.paperforge.app.model.PointN
import cn.paperforge.app.model.Quad
import cn.paperforge.app.model.SourceCrop
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class PageResource(val id: String, val role: String, val path: String)

/** Durable resources only. Regenerable thumbnails and OCR caches never enter this graph. */
object PageResources {
    /** Old finished workbook pixels were labelled ORIGINAL. Relabel without altering pixels. */
    fun normalizedAppearance(page: PageRow): PageRow {
        val json = metadata(page)
        val flat = json.optJSONObject("flatDocument") ?: return page
        if (flat.optInt("appearanceModel") >= 2) return page
        flat.put("appearanceModel", 2).put("bakedFilter", "WORKBOOK").put("bakedStrength", 1f)
        return page.copy(
            filter = if (page.filter == "ORIGINAL") "WORKBOOK" else page.filter,
            enhanceStrength = if (page.filter == "ORIGINAL") 1f else page.enhanceStrength,
            processingMetadata = json.toString(),
        )
    }

    fun withoutOcrRecord(page: PageRow): String {
        val json = metadata(page)
        json.remove("ocrRecord")
        val resources = json.optJSONArray("resources")
        if (resources != null)
            json.put(
                "resources",
                JSONArray().apply {
                    for (i in 0 until resources.length()) if (
                        resources.getJSONObject(i).optString("role") != "ocr-record"
                    )
                        put(resources.get(i))
                },
            )
        return json.toString()
    }

    fun withOcrRecord(page: PageRow, file: File): String {
        val json = JSONObject(withoutOcrRecord(page)).put("format", 1)
        val resources =
            json.optJSONArray("resources") ?: JSONArray().also { json.put("resources", it) }
        val id = UUID.randomUUID().toString()
        resources.put(JSONObject().put("id", id).put("role", "ocr-record").put("path", file.path))
        return json.put("ocrRecord", id).toString()
    }

    fun metadata(page: PageRow) = JSONObject(page.processingMetadata)

    fun entries(page: PageRow): List<PageResource> {
        val array = metadata(page).optJSONArray("resources") ?: return emptyList()
        return (0 until array.length()).map {
            array.getJSONObject(it).let { r ->
                PageResource(r.getString("id"), r.getString("role"), r.getString("path"))
            }
        }
    }

    /**
     * Recover a retained camera crop for the crop tool, reprocessing and original comparison.
     *
     * Turns, straightening and crops applied to the finished page afterwards (auto-orient at capture, the 90° turns,
     * OCR's orientation and deskew, book split, edge detection) are carried onto the photo, so the photo is shown the
     * way the page is now. Before, any of them made this return the finished page itself, and the crop tool showed the
     * enhanced black-and-white output, which could not be widened back to the photo.
     */
    fun sourceAppearance(page: PageRow): PageRow {
        val json = metadata(page)
        if (!json.has("flatDocument")) return page
        val steps = json.optJSONArray("steps") ?: return page
        val resources = entries(page).associateBy { it.id }
        // A page cropped again keeps its earlier steps, so the newest step that started from a camera photo
        // holds the crop now in use. A step that started from an earlier finished page is not a source.
        val outputs =
            (0 until steps.length())
                .mapNotNull { resources[steps.getJSONObject(it).optString("output")]?.path }
                .toSet()
        for (i in steps.length() - 1 downTo 0) {
            val step = steps.getJSONObject(i)
            val geometry = step.optJSONObject("sourceGeometry") ?: continue
            val file = resources[step.optString("original")]?.path ?: continue
            if (file in outputs || !File(file).isFile) continue
            val sourceCorners = Quad.decode(geometry.getString("corners"))
            val sourceRotation = geometry.optInt("rotation")
            val sourceDeskew = geometry.optDouble("deskewDegrees", 0.0).toFloat()
            val crop = Quad.decode(page.corners)
            val corners =
                if (crop == Quad.Full) sourceCorners
                else
                    cropOnPhoto(crop, step, resources, page.original, sourceCorners, sourceRotation, sourceDeskew)
                        ?: return page
            return page.copy(
                original = file,
                corners = corners.encode(),
                // Quarter turns and small straightening angles both turn the cut-out page, so they add up.
                rotation = Math.floorMod(sourceRotation + page.rotation, 360),
                deskewDegrees = sourceDeskew + page.deskewDegrees,
                outputAspect = geometry.optDouble("outputAspect", 0.0).toFloat(),
                filter = "ORIGINAL",
                brightness = 0f,
                contrast = 1f,
                processingMetadata =
                    JSONObject(json.toString()).apply { remove("flatDocument") }.toString(),
            )
        }
        return page
    }

    /**
     * A crop of the finished page (a book-split half, a detected or hand-drawn outline) on the camera photo: each
     * corner follows the flattening grid back to the working input, then the photo crop the input was cut from. Only
     * when the newest step made the current output from the photo itself, and was not straightened; otherwise null.
     */
    private fun cropOnPhoto(
        crop: Quad,
        step: JSONObject,
        resources: Map<String, PageResource>,
        output: String,
        sourceCorners: Quad,
        sourceRotation: Int,
        sourceDeskew: Float,
    ): Quad? {
        if (sourceDeskew != 0f || resources[step.optString("output")]?.path != output) return null
        val grid =
            resources[step.optString("grid")]?.path?.let(::File)?.takeIf { it.isFile }?.let {
                runCatching { DewarpGrid.read(it) }.getOrNull()
            } ?: return null
        val mapped =
            Quad(
                crop.points.map {
                    SourceCrop.onPhoto(grid.inputPoint(it), sourceCorners, sourceRotation).let { p ->
                        PointN(p.x.coerceIn(0f, 1f), p.y.coerceIn(0f, 1f))
                    }
                }
            )
        return mapped.takeIf { it.valid() }
    }

    fun paths(page: PageRow) = (listOf(page.original) + entries(page).map { it.path }).toSet()

    fun remap(page: PageRow, map: (String) -> String): PageRow {
        val json = metadata(page)
        json.optJSONArray("resources")?.let { array ->
            for (i in 0 until array.length()) {
                val resource = array.getJSONObject(i)
                resource.put("path", map(resource.getString("path")))
            }
        }
        return page.copy(original = map(page.original), processingMetadata = json.toString())
    }

    fun withDewarp(
        page: PageRow,
        input: File,
        grid: File,
        output: File,
        strength: Float,
        modelSha256: String,
        algorithm: String = "mnn-displacement-240-v2",
    ): String {
        val json = metadata(page).put("format", 1)
        val resources =
            json.optJSONArray("resources") ?: JSONArray().also { json.put("resources", it) }
        fun resource(role: String, path: String): String {
            val id = UUID.randomUUID().toString()
            resources.put(JSONObject().put("id", id).put("role", role).put("path", path))
            return id
        }
        val source = resource("source-original", page.original)
        val rendered = resource("dewarp-input", input.path)
        val field = resource("dewarp-grid", grid.path)
        val result = resource("dewarp-output", output.path)
        val steps = json.optJSONArray("steps") ?: JSONArray().also { json.put("steps", it) }
        steps.put(
            JSONObject()
                .put("kind", "dewarp")
                .put("algorithm", algorithm)
                .apply {
                    if (modelSha256.matches(Regex("[0-9a-f]{64}"))) put("modelSha256", modelSha256)
                    else put("implementationVersion", modelSha256)
                }
                .put("strength", strength)
                .put("created", System.currentTimeMillis())
                .put("original", source)
                .put("input", rendered)
                .put("grid", field)
                .put("output", result)
                .put(
                    "sourceGeometry",
                    JSONObject()
                        .put("corners", page.corners)
                        .put("rotation", page.rotation)
                        .put("deskewDegrees", page.deskewDegrees)
                        .put("outputAspect", page.outputAspect),
                )
        )
        return json.toString()
    }
}
