package com.annapet

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

data class SpecialAction(
    val id: String,
    val image: String,
    val weight: Int,
    val durationSec: Int,
    val dialogue: String?,
    val sticker: String?,
    val frames: List<String> = listOf(image)
)

data class SequenceDef(
    val id: String,
    val trigger: String?,
    val frames: List<String>,
    val durationsMs: List<Long>
)

data class OutfitInfo(
    val name: String,
    val displayName: String,
    val autoTime: String?,          // 例如 "07:00-22:00"，可跨午夜 "22:00-07:00"
    val specialActions: List<SpecialAction>,
    val builtin: Boolean = false,
    // v1.2.0：表情變體 / 連續幀 / 網格動畫（規格書 v2.4 第10節）
    val expressions: List<String> = emptyList(),
    val sequences: Map<String, SequenceDef> = emptyMap(),
    val staticOnly: Boolean = false,
    val animationEnabled: Boolean = true,
    // v1.2.1 顯示大小：outfit.json "scale" 整套倍率、"action_scales":{"sit":0.9} 單動作覆寫
    val displayScale: Float = 1f,
    val actionScales: Map<String, Float> = emptyMap()
)

data class DialogueLine(val text: String, val sticker: String?)

data class StickerInfo(val id: String, val displayName: String)

data class CharacterInfo(val name: String, val species: String, val personality: List<String>)

/**
 * 素材載入中樞。程式只認檔案介面，不認角色（通用化）。
 *
 * 載入優先序（同名素材）：外部 zip 包 > 外部散檔 > 內建 assets。
 * 外部目錄 = getExternalFilesDir(null)（Android/data/<package>/files/）：
 *   outfits/packs/<組名>.zip      outfits/loose/<組名>/pet_*.png + outfit.json
 *   stickers/packs/ *.zip          stickers/loose/sticker_<name>.png
 *   dialogue/packs/ *.zip          dialogue/loose/ *.json
 *   import/                       待掃描匯入
 * 內建：assets/outfits/<組名>/、assets/stickers/、assets/dialogue/default.json
 *       （assets/pet/ 為舊規格相容路徑，視為 default 組的最後 fallback）
 *
 * zip 直接讀取不解壓：需要哪張圖才解碼哪個條目，Bitmap 走 LRU 快取。
 */
class AssetRepository(private val context: Context) {

    companion object { val BUILTIN_OUTFITS = setOf("default", "maid") }

    val externalRoot: File = context.getExternalFilesDir(null) ?: context.filesDir

    val outfitsPacksDir = File(externalRoot, "outfits/packs")
    val outfitsLooseDir = File(externalRoot, "outfits/loose")
    val stickersPacksDir = File(externalRoot, "stickers/packs")
    val stickersLooseDir = File(externalRoot, "stickers/loose")
    val dialoguePacksDir = File(externalRoot, "dialogue/packs")
    val dialogueLooseDir = File(externalRoot, "dialogue/loose")
    val importDir = File(externalRoot, "import")
    val importDoneDir = File(importDir, "done")

    private val bitmapCache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun ensureDirs() {
        listOf(
            outfitsPacksDir, outfitsLooseDir, stickersPacksDir, stickersLooseDir,
            dialoguePacksDir, dialogueLooseDir, importDir, importDoneDir
        ).forEach { it.mkdirs() }
    }

    fun clearCache() = bitmapCache.evictAll()

    // ---------- 角色身分 ----------

    fun character(): CharacterInfo {
        val json = readExternalText(File(externalRoot, "character.json"))
            ?: readAssetText("character.json")
        if (json != null) {
            try {
                val o = JSONObject(json)
                val tags = mutableListOf<String>()
                o.optJSONArray("personality")?.let { arr ->
                    for (i in 0 until arr.length()) tags.add(arr.optString(i))
                }
                return CharacterInfo(
                    o.optString("name", "桌寵"),
                    o.optString("species", ""),
                    tags
                )
            } catch (_: Exception) { /* 落到預設 */ }
        }
        return CharacterInfo("桌寵", "", emptyList())
    }

    // ---------- 衣櫥 ----------

    /** 服裝清單 = zip 包與散檔資料夾與內建的聯集，同名只出現一次。 */
    fun listOutfits(): List<OutfitInfo> {
        ensureDirs()
        val names = linkedSetOf<String>()
        outfitsPacksDir.listFiles { f -> f.isFile && f.extension.equals("zip", true) }
            ?.forEach { names.add(it.nameWithoutExtension) }
        outfitsLooseDir.listFiles { f -> f.isDirectory }
            ?.forEach { names.add(it.name) }
        assetList("outfits").forEach { names.add(it) }
        if (names.isEmpty()) names.add("default")
        // default 永遠排第一
        val sorted = names.sortedWith(compareBy({ it != "default" }, { it }))
        return sorted.map { outfitInfo(it) }
    }

    fun outfitInfo(name: String): OutfitInfo {
        val jsonText = readOutfitFileText(name, "outfit.json")
        var display = name
        var autoTime: String? = null
        val specials = mutableListOf<SpecialAction>()
        var expressions = listOf<String>()
        var sequences = mapOf<String, SequenceDef>()
        var staticOnly = false
        var animationEnabled = true
        var displayScale = 1f
        var actionScales = mapOf<String, Float>()
        if (jsonText != null) {
            try {
                val o = JSONObject(jsonText)
                display = o.optString("display_name", name).ifEmpty { name }
                autoTime = o.optString("auto_time", "").ifEmpty { null }
                o.optJSONArray("special_actions")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val a = arr.optJSONObject(i) ?: continue
                        val image = a.optString("image", "")
                        if (image.isEmpty()) continue
                        specials.add(
                            SpecialAction(
                                id = a.optString("id", image),
                                image = image,
                                weight = a.optInt("weight", 1).coerceAtLeast(1),
                                durationSec = a.optInt("duration_sec", 3).coerceIn(1, 30),
                                dialogue = a.optString("dialogue", "").ifEmpty { null },
                                sticker = a.optString("sticker", "").ifEmpty { null },
                                frames = a.optJSONArray("frames")?.let { fa ->
                                    (0 until fa.length()).map { fa.optString(it) }
                                        .filter { it.isNotEmpty() }
                                }?.ifEmpty { listOf(image) } ?: listOf(image)
                            )
                        )
                    }
                }
                expressions = o.optJSONArray("expressions")?.let { arr ->
                    (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotEmpty() }
                } ?: emptyList()
                staticOnly = o.optBoolean("static_only", false)
                displayScale = o.optDouble("scale", 1.0).toFloat().coerceIn(0.3f, 3f)
                o.optJSONObject("action_scales")?.let { sc ->
                    val map = mutableMapOf<String, Float>()
                    for (k in sc.keys()) map[k] =
                        sc.optDouble(k, 1.0).toFloat().coerceIn(0.3f, 3f)
                    actionScales = map
                }
                o.optJSONObject("animation")?.let { anim ->
                    animationEnabled = anim.optBoolean("enabled", true)
                }
                o.optJSONObject("sequences")?.let { seqObj ->
                    val map = mutableMapOf<String, SequenceDef>()
                    for (id in seqObj.keys()) {
                        val def = seqObj.optJSONObject(id) ?: continue
                        val frames = def.optJSONArray("frames")?.let { fa ->
                            (0 until fa.length()).map { fa.optString(it) }.filter { it.isNotEmpty() }
                        } ?: emptyList()
                        if (frames.isEmpty()) continue
                        val durs = def.optJSONArray("durations_ms")?.let { da ->
                            (0 until da.length()).map { da.optLong(it, 500L).coerceIn(50L, 5000L) }
                        } ?: emptyList()
                        val frameMs = def.optLong("frame_ms", 500L).coerceIn(50L, 5000L)
                        map[id] = SequenceDef(
                            id = id,
                            trigger = def.optString("trigger", "").ifEmpty { null },
                            frames = frames,
                            durationsMs = frames.indices.map { durs.getOrElse(it) { frameMs } }
                        )
                    }
                    sequences = map
                }
            } catch (_: Exception) { /* outfit.json 壞掉就用資料夾名，不崩潰 */ }
        }
        return OutfitInfo(name, display, autoTime, specials,
            // v1.2.1：內建只認素體+女僕裝；其他套（含同名匯入包）永遠可刪
            builtin = name in BUILTIN_OUTFITS && assetExists("outfits/$name/outfit.json"),
            expressions = expressions, sequences = sequences,
            staticOnly = staticOnly, animationEnabled = animationEnabled,
            displayScale = displayScale, actionScales = actionScales)
    }

    /** 讀某套服裝內的文字檔（outfit.json），優先序 zip > 散檔 > assets。 */
    private fun readOutfitFileText(outfit: String, fileName: String): String? {
        readZipEntryText(File(outfitsPacksDir, "$outfit.zip"), fileName)?.let { return it }
        readExternalText(File(File(outfitsLooseDir, outfit), fileName))?.let { return it }
        return readAssetText("outfits/$outfit/$fileName")
    }

    /**
     * 載入動作圖。某套缺圖時 fallback 到 default 組同名圖；全缺回 null（呼叫端保留上一張）。
     * @param imageFile 例如 "pet_idle.png" 或特典動作的 image 欄位
     */
    fun loadPetBitmap(outfit: String, imageFile: String): Bitmap? {
        val key = "pet:$outfit/$imageFile"
        bitmapCache.get(key)?.let { return it }
        val bmp = loadPetBitmapUncached(outfit, imageFile)
            ?: if (outfit != "default") loadPetBitmapUncached("default", imageFile) else null
        if (bmp != null) bitmapCache.put(key, bmp)
        return bmp
    }

    private fun loadPetBitmapUncached(outfit: String, imageFile: String): Bitmap? {
        readZipEntryBytes(File(outfitsPacksDir, "$outfit.zip"), imageFile)
            ?.let { return decode(it) }
        val loose = File(File(outfitsLooseDir, outfit), imageFile)
        if (loose.isFile) decodeFile(loose)?.let { return it }
        readAssetBytes("outfits/$outfit/$imageFile")?.let { return decode(it) }
        if (outfit == "default") {
            // 舊規格相容：assets/pet/pet_idle.png
            readAssetBytes("pet/$imageFile")?.let { return decode(it) }
        }
        return null
    }

    fun hasPetImage(outfit: String, imageFile: String): Boolean {
        if (zipHasEntry(File(outfitsPacksDir, "$outfit.zip"), imageFile)) return true
        if (File(File(outfitsLooseDir, outfit), imageFile).isFile) return true
        if (assetExists("outfits/$outfit/$imageFile")) return true
        if (outfit != "default") return hasPetImage("default", imageFile)
        return assetExists("pet/$imageFile")
    }

    /** 只查該套自己有沒有圖（不 fallback default）：表情/序列缺圖判斷用。 */
    fun hasOwnPetImage(outfit: String, imageFile: String): Boolean {
        if (zipHasEntry(File(outfitsPacksDir, "$outfit.zip"), imageFile)) return true
        if (File(File(outfitsLooseDir, outfit), imageFile).isFile) return true
        return assetExists("outfits/$outfit/$imageFile")
    }

    /** 刪除匯入的服裝（zip 包+散檔）；內建不可刪。回傳是否刪到東西。 */
    fun deleteImportedOutfit(name: String): Boolean {
        var removed = false
        val zip = File(outfitsPacksDir, "$name.zip")
        if (zip.isFile) removed = zip.delete() || removed
        val loose = File(outfitsLooseDir, name)
        if (loose.isDirectory) removed = loose.deleteRecursively() || removed
        clearCache(); return removed
    }
    fun hasImportedOutfit(name: String): Boolean =
        File(outfitsPacksDir, "$name.zip").isFile || File(outfitsLooseDir, name).isDirectory
    /** 把一套服裝打包成 zip bytes（匯出用）：九動作+特典+outfit.json，來源 zip>散檔>內建。 */
    fun buildOutfitZip(name: String): ByteArray? {
        val info = outfitInfo(name)
        val files = linkedSetOf("outfit.json", "dialogue.json")
        listOf("idle","walk","sit","stretch","sleep","drag","shy","happy","watch")
            .forEach { files.add("pet_$it.png") }
        info.specialActions.forEach { files.addAll(it.frames) }
        info.expressions.forEach { files.add("pet_idle_$it.png") }
        info.sequences.values.forEach { files.addAll(it.frames) }
        val baos = java.io.ByteArrayOutputStream()
        var count = 0
        java.util.zip.ZipOutputStream(baos).use { zos ->
            for (f in files) {
                val bytes = readZipEntryBytes(File(outfitsPacksDir, "$name.zip"), f)
                    ?: File(File(outfitsLooseDir, name), f).takeIf { it.isFile }?.readBytes()
                    ?: readAssetBytes("outfits/$name/$f") ?: continue
                zos.putNextEntry(java.util.zip.ZipEntry(f)); zos.write(bytes); zos.closeEntry()
                count++
            }
        }
        return if (count > 0) baos.toByteArray() else null
    }
    fun listImportedPacks(): List<Pair<String, File>> {
        ensureDirs(); val out = mutableListOf<Pair<String, File>>()
        listOf("服裝包" to outfitsPacksDir, "表情包" to stickersPacksDir,
            "台詞包" to dialoguePacksDir).forEach { (label, dir) ->
            dir.listFiles { f -> f.isFile }?.sortedBy { it.name }
                ?.forEach { out.add("$label：${it.name}" to it) }
        }
        dialogueLooseDir.listFiles { f -> f.isFile && f.extension.equals("json", true) }
            ?.sortedBy { it.name }?.forEach { out.add("台詞包：${it.name}" to it) }
        stickersLooseDir.listFiles { f -> f.isFile }?.sortedBy { it.name }
            ?.forEach { out.add("表情散檔：${it.name}" to it) }
        return out
    }
    fun deleteImportedFile(file: File): Boolean { val r = file.delete(); clearCache(); return r }

    // ---------- 表情包 ----------
    // 選單掃描式（v1.0.7）：不寫死清單。掃 assets/stickers/、stickers/loose/、
    // stickers/packs/*.zip 內的 sticker_<id>.png（也接受 <id>.png），檔名即 id。
    // 中文顯示名可選：任一來源的 stickers.json（{"<id>":"顯示名"}，外部優先），
    // 沒有對照就顯示 id 本身。換/加表情只需放圖（+可選改 stickers.json），不改程式。

    fun listStickers(): List<StickerInfo> {
        ensureDirs()
        val ids = linkedSetOf<String>()
        fun addFileName(name: String) {
            val base = name.substringAfterLast('/')
            if (!base.endsWith(".png", true)) return
            val id = base.dropLast(4).removePrefix("sticker_")
            if (id.isNotEmpty()) ids.add(id)
        }
        assetList("stickers").forEach { addFileName(it) }
        stickersLooseDir.listFiles { f -> f.isFile }?.forEach { addFileName(it.name) }
        stickersPacksDir.listFiles { f -> f.isFile && f.extension.equals("zip", true) }
            ?.sortedBy { it.name }?.forEach { pack -> zipEntryNames(pack).forEach { addFileName(it) } }
        val names = stickerDisplayNames()
        // 已知順序（stickers.json 內建表順序）在前，新表情依 id 排序在後
        val order = names.keys.toList()
        val sorted = ids.sortedWith(compareBy({ order.indexOf(it).let { i -> if (i < 0) Int.MAX_VALUE else i } }, { it }))
        return sorted.map { StickerInfo(it, names[it] ?: it) }
    }

    /** 顯示名對照：內建 assets/stickers/stickers.json < 散檔 < zip 包（後者覆蓋）。 */
    private fun stickerDisplayNames(): Map<String, String> {
        val out = linkedMapOf<String, String>()
        fun merge(text: String?) {
            if (text.isNullOrBlank()) return
            try {
                val o = JSONObject(text)
                val keys = o.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = o.optString(k, "")
                    if (v.isNotEmpty()) out[k] = v
                }
            } catch (_: Exception) { /* 壞掉的對照表跳過，顯示 id */ }
        }
        merge(readAssetText("stickers/stickers.json"))
        merge(readExternalText(File(stickersLooseDir, "stickers.json")))
        stickersPacksDir.listFiles { f -> f.isFile && f.extension.equals("zip", true) }
            ?.sortedBy { it.name }?.forEach { merge(readZipEntryText(it, "stickers.json")) }
        return out
    }

    fun loadSticker(name: String): Bitmap? {
        val fileName = "sticker_$name.png"
        val key = "sticker:$fileName"
        bitmapCache.get(key)?.let { return it }
        var bmp: Bitmap? = null
        // zip 包：任一包內含此檔（依檔名排序，後者覆蓋前者 → 倒序找第一個命中）
        val packs = stickersPacksDir.listFiles { f -> f.isFile && f.extension.equals("zip", true) }
            ?.sortedByDescending { it.name } ?: emptyList()
        for (pack in packs) {
            val bytes = readZipEntryBytes(pack, fileName)
            if (bytes != null) { bmp = decode(bytes); break }
        }
        if (bmp == null) {
            val loose = File(stickersLooseDir, fileName)
            if (loose.isFile) bmp = decodeFile(loose)
        }
        if (bmp == null) bmp = readAssetBytes("stickers/$fileName")?.let { decode(it) }
        if (bmp == null) { // 相容無 sticker_ 前綴的 <id>.png
            val plain = "$name.png"
            for (pack in packs) {
                val bytes = readZipEntryBytes(pack, plain)
                if (bytes != null) { bmp = decode(bytes); break }
            }
            if (bmp == null) File(stickersLooseDir, plain).takeIf { it.isFile }
                ?.let { bmp = decodeFile(it) }
            if (bmp == null) bmp = readAssetBytes("stickers/$plain")?.let { decode(it) }
        }
        bmp?.let { val clean = removeWhiteBackground(it); bitmapCache.put(key, clean); return clean }
        return bmp
    }

    // ---------- 台詞庫 ----------

    /** 可選台詞包名稱（"all" 之外）：外部散檔 json + zip 包名 + 內建 default */
    fun listDialoguePacks(): List<String> {
        ensureDirs()
        val names = linkedSetOf("default")
        dialogueLooseDir.listFiles { f -> f.isFile && f.extension.equals("json", true) }
            ?.forEach { names.add(it.name) }
        dialoguePacksDir.listFiles { f -> f.isFile && f.extension.equals("zip", true) }
            ?.forEach { names.add(it.name) }
        return names.toList()
    }

    /**
     * 載入台詞：情境 -> 台詞清單。
     * selection="all" 時內建 + 全部外部包混用；指定檔名時只用該包（找不到則退回內建）。
     */
    fun loadDialogue(selection: String): Map<String, List<DialogueLine>> {
        ensureDirs()
        val merged = mutableMapOf<String, MutableList<DialogueLine>>()
        fun merge(jsonText: String?) {
            if (jsonText.isNullOrBlank()) return
            try {
                val root = JSONObject(jsonText)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val ctx = keys.next()
                    val arr: JSONArray = root.optJSONArray(ctx) ?: continue
                    val list = merged.getOrPut(ctx) { mutableListOf() }
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val text = item.optString("text", "")
                        if (text.isEmpty()) continue
                        list.add(DialogueLine(text, item.optString("sticker", "").ifEmpty { null }))
                    }
                }
            } catch (_: Exception) { /* 壞掉的台詞包跳過，不崩潰 */ }
        }

        if (selection == "all" || selection == "default") {
            merge(readAssetText("dialogue/default.json"))
        }
        if (selection == "all") {
            dialogueLooseDir.listFiles { f -> f.isFile && f.extension.equals("json", true) }
                ?.sortedBy { it.name }?.forEach { merge(readExternalText(it)) }
            dialoguePacksDir.listFiles { f -> f.isFile && f.extension.equals("zip", true) }
                ?.sortedBy { it.name }?.forEach { pack ->
                    zipEntryNames(pack).filter { it.endsWith(".json", true) }
                        .forEach { entry -> merge(readZipEntryText(pack, entry)) }
                }
        } else if (selection != "default") {
            val loose = File(dialogueLooseDir, selection)
            val pack = File(dialoguePacksDir, selection)
            when {
                loose.isFile -> merge(readExternalText(loose))
                pack.isFile -> zipEntryNames(pack).filter { it.endsWith(".json", true) }
                    .forEach { entry -> merge(readZipEntryText(pack, entry)) }
                else -> merge(readAssetText("dialogue/default.json"))
            }
        }
        return merged
    }

    /** 服裝專屬台詞（v1.2.0）：zip/散檔/內建的 dialogue.json，格式同台詞包。
     *  無專屬台詞回傳空 map，呼叫端退回預設台詞。 */
    fun loadOutfitDialogue(outfit: String): Map<String, List<DialogueLine>> {
        val jsonText = readOutfitFileText(outfit, "dialogue.json") ?: return emptyMap()
        val merged = mutableMapOf<String, MutableList<DialogueLine>>()
        try {
            val root = JSONObject(jsonText)
            val keys = root.keys()
            while (keys.hasNext()) {
                val ctx = keys.next()
                val arr: JSONArray = root.optJSONArray(ctx) ?: continue
                val list = merged.getOrPut(ctx) { mutableListOf() }
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val text = item.optString("text", "")
                    if (text.isEmpty()) continue
                    list.add(DialogueLine(text, item.optString("sticker", "").ifEmpty { null }))
                }
            }
        } catch (_: Exception) { return emptyMap() }
        return merged
    }

    // ---------- 底層讀取 ----------

    private fun assetList(path: String): List<String> =
        try { context.assets.list(path)?.toList() ?: emptyList() } catch (_: Exception) { emptyList() }

    private fun assetExists(path: String): Boolean =
        try { context.assets.open(path).use { true } } catch (_: Exception) { false }

    private fun readAssetBytes(path: String): ByteArray? =
        try { context.assets.open(path).use { it.readBytes() } } catch (_: Exception) { null }

    private fun readAssetText(path: String): String? =
        readAssetBytes(path)?.toString(Charsets.UTF_8)

    private fun readExternalText(file: File): String? =
        try { if (file.isFile) file.readText(Charsets.UTF_8) else null } catch (_: Exception) { null }

    /**
     * 在 zip 內找條目：根目錄直接命中優先；否則接受「多包一層資料夾」
     * （條目以 /<fileName> 結尾且只有一層前綴），自動攤平。
     */
    private fun findEntry(zip: ZipFile, fileName: String): java.util.zip.ZipEntry? {
        zip.getEntry(fileName)?.let { return it }
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            if (e.isDirectory) continue
            val name = e.name
            if (name.endsWith("/$fileName") && name.count { it == '/' } == 1) return e
        }
        return null
    }

    private fun readZipEntryBytes(zipFile: File, entryName: String): ByteArray? {
        if (!zipFile.isFile) return null
        return try {
            ZipFile(zipFile).use { zip ->
                val entry = findEntry(zip, entryName) ?: return null
                // 防 zip bomb：單條目解壓上限 50MB
                if (entry.size > 50L * 1024 * 1024) return null
                zip.getInputStream(entry).use { it.readBytes() }
            }
        } catch (_: Exception) { null }
    }

    private fun readZipEntryText(zipFile: File, entryName: String): String? =
        readZipEntryBytes(zipFile, entryName)?.toString(Charsets.UTF_8)

    private fun zipHasEntry(zipFile: File, entryName: String): Boolean {
        if (!zipFile.isFile) return false
        return try {
            ZipFile(zipFile).use { findEntry(it, entryName) != null }
        } catch (_: Exception) { false }
    }

    fun zipEntryNames(zipFile: File): List<String> {
        if (!zipFile.isFile) return emptyList()
        return try {
            ZipFile(zipFile).use { zip ->
                val names = mutableListOf<String>()
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (!e.isDirectory) names.add(e.name)
                }
                names
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        val sample = sampleSize(opts.outWidth, opts.outHeight, 768)
        val o2 = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o2)?.let { processBitmap(it) }
    }

    private fun decodeFile(file: File): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        val sample = sampleSize(opts.outWidth, opts.outHeight, 768)
        val o2 = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeFile(file.absolutePath, o2)?.let { processBitmap(it) }
    }

    /**
     * 素材去背 alpha 偏低（主體約 50%），導致最不透明仍半透明。
     * 正規化：alpha>20 者加倍封頂 255，低 alpha 邊緣保留漸層。
     */
    private fun normalizeAlpha(src: Bitmap): Bitmap {
        val bmp = if (src.isMutable) src else src.copy(Bitmap.Config.ARGB_8888, true) ?: return src
        val w = bmp.width; val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            val c = pixels[i]
            val a = android.graphics.Color.alpha(c)
            if (a in 21..254) {
                val na = minOf(255, a * 2)
                pixels[i] = android.graphics.Color.argb(
                    na, android.graphics.Color.red(c),
                    android.graphics.Color.green(c), android.graphics.Color.blue(c)
                )
            }
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        return bmp
    }


    /**
     * 載入後處理：綠幕/藍幕圖走 chroma key 去背（v1.0.9，之後素材改幕色出圖），
     * 一般透明 PNG 走 alpha 正規化。偵測：四角不透明、顏色一致、綠或藍通道強勢主導
     * 才啟用，避免誤傷既有透明圖與正常服裝色（幕色須避開服裝/髮色，見規格）。
     */
    private fun processBitmap(src: Bitmap): Bitmap = chromaKey(src) ?: normalizeAlpha(src)

    private fun chromaKey(src: Bitmap): Bitmap? {
        val w = src.width; val h = src.height
        if (w < 16 || h < 16) return null
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        // 四角 8x8 平均色
        fun corner(cx: Int, cy: Int): IntArray {
            var r = 0L; var g = 0L; var b = 0L; var a = 0L; var n = 0
            for (y in cy until minOf(cy + 8, h)) for (x in cx until minOf(cx + 8, w)) {
                val c = pixels[y * w + x]
                r += android.graphics.Color.red(c); g += android.graphics.Color.green(c)
                b += android.graphics.Color.blue(c); a += android.graphics.Color.alpha(c); n++
            }
            return intArrayOf((r / n).toInt(), (g / n).toInt(), (b / n).toInt(), (a / n).toInt())
        }
        val corners = listOf(corner(0, 0), corner(w - 8, 0), corner(0, h - 8), corner(w - 8, h - 8))
        if (corners.any { it[3] < 200 }) return null // 角落透明 = 已去背圖，不處理
        val key = intArrayOf(
            corners.map { it[0] }.sorted()[1], corners.map { it[1] }.sorted()[1],
            corners.map { it[2] }.sorted()[1])
        fun dist(c: IntArray) = kotlin.math.sqrt(
            ((c[0] - key[0]) * (c[0] - key[0]) + (c[1] - key[1]) * (c[1] - key[1]) +
             (c[2] - key[2]) * (c[2] - key[2])).toDouble())
        if (corners.any { dist(it) > 60 }) return null // 四角幕色不一致（漸層/有景物）不啟用
        val dom = if (key[1] >= key[2]) 1 else 2 // 主導通道：1=綠幕 2=藍幕
        val others = listOf(0, 1, 2).filter { it != dom }
        if (key[dom] - maxOf(key[others[0]], key[others[1]]) < 80) return null
        // 去背：與幕色距離做 alpha 漸層（40 全透明、110 全不透明），邊緣 despill 去色邊
        for (i in pixels.indices) {
            val c = pixels[i]
            val rgb = intArrayOf(android.graphics.Color.red(c),
                android.graphics.Color.green(c), android.graphics.Color.blue(c))
            val d = dist(rgb)
            val a = when {
                d <= 40 -> 0
                d >= 110 -> android.graphics.Color.alpha(c)
                else -> (android.graphics.Color.alpha(c) * (d - 40) / 70).toInt()
            }
            if (a == 0) { pixels[i] = 0; continue }
            if (d < 160) { // despill：主導通道壓到不超過其他通道最大值，避免綠/藍邊
                val cap = maxOf(rgb[others[0]], rgb[others[1]])
                if (rgb[dom] > cap) rgb[dom] = cap
            }
            pixels[i] = android.graphics.Color.argb(a, rgb[0], rgb[1], rgb[2])
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    /** 表情去背（v1.0.8）：從邊緣 flood-fill 清除近白背景，內部白色保留。 */
    private fun removeWhiteBackground(src: Bitmap): Bitmap {
        val w = src.width; val h = src.height
        if (w == 0 || h == 0) return src
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        fun isWhite(c: Int) = android.graphics.Color.alpha(c) > 200 &&
            android.graphics.Color.red(c) > 242 && android.graphics.Color.green(c) > 242 &&
            android.graphics.Color.blue(c) > 242
        val seen = BooleanArray(w * h)
        val queue = ArrayDeque<Int>()
        for (x in 0 until w) { queue.add(x); queue.add((h - 1) * w + x) }
        for (y in 0 until h) { queue.add(y * w); queue.add(y * w + w - 1) }
        while (queue.isNotEmpty()) {
            val i = queue.removeFirst()
            if (seen[i] || !isWhite(pixels[i])) continue
            seen[i] = true; pixels[i] = 0
            val x = i % w; val y = i / w
            if (x > 0) queue.add(i - 1)
            if (x < w - 1) queue.add(i + 1)
            if (y > 0) queue.add(i - w)
            if (y < h - 1) queue.add(i + w)
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    private fun sampleSize(w: Int, h: Int, maxDim: Int): Int {
        var s = 1
        var cw = w
        var ch = h
        while (cw / 2 >= maxDim || ch / 2 >= maxDim) {
            cw /= 2; ch /= 2; s *= 2
            if (s >= 16) break
        }
        return s
    }
}
