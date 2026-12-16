package com.annapet

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

/**
 * 匯入功能：SAF 檔案選擇器（不需儲存權限）+ import/ 資料夾掃描。
 * 驗證：只收 .json/.zip；zip 內只允許 .png/.json；拒絕 zip slip（../、絕對路徑）；
 * 單檔上限 50MB。失敗回傳錯誤訊息字串，成功回傳 null。不崩潰。
 *
 * 服裝/表情 zip 採「直接讀 zip」模式：整包存入 packs/，不解壓散檔。
 */
class Importer(private val context: Context, private val repo: AssetRepository) {

    companion object {
        const val MAX_BYTES = 50L * 1024 * 1024
    }

    enum class Kind { DIALOGUE_JSON, OUTFIT_ZIP, STICKER_ZIP }

    /** 從 SAF Uri 匯入。回傳 null=成功，否則錯誤說明。 */
    fun importFromUri(uri: Uri, kind: Kind): String? {
        val name = queryDisplayName(uri) ?: return "讀不到檔名"
        val ext = name.substringAfterLast('.', "").lowercase()
        when (kind) {
            Kind.DIALOGUE_JSON -> if (ext != "json") return "台詞包必須是 .json 檔"
            else -> if (ext != "zip") return "服裝包／表情包必須是 .zip 檔"
        }
        repo.ensureDirs()
        val tmp = File(context.cacheDir, "import_tmp_${System.currentTimeMillis()}.$ext")
        try {
            val size = copyUriToFile(uri, tmp) ?: return "讀取檔案失敗"
            if (size > MAX_BYTES) return "檔案超過 50MB 上限"
            return when (kind) {
                Kind.DIALOGUE_JSON -> installDialogueJson(tmp, name)
                Kind.OUTFIT_ZIP -> installZipPack(tmp, name, repo.outfitsPacksDir, expectOutfit = true)
                Kind.STICKER_ZIP -> installZipPack(tmp, name, repo.stickersPacksDir, expectOutfit = false)
            }
        } finally {
            tmp.delete()
        }
    }

    /**
     * 掃描 import/ 內的 .zip/.json 批次匯入，成功者移到 import/done/。
     * 回傳每檔的結果說明清單（給 UI 顯示）。
     */
    fun scanImportFolder(): List<String> {
        repo.ensureDirs()
        val files = repo.importDir.listFiles { f ->
            f.isFile && (f.extension.equals("zip", true) || f.extension.equals("json", true))
        }?.sortedBy { it.name } ?: emptyList()
        if (files.isEmpty()) return listOf("import/ 資料夾是空的，沒有可匯入的檔案")

        val results = mutableListOf<String>()
        for (file in files) {
            if (file.length() > MAX_BYTES) {
                results.add("✗ ${file.name}：超過 50MB 上限")
                continue
            }
            val error: String? = when {
                file.extension.equals("json", true) -> installDialogueJson(file, file.name)
                else -> {
                    // 依內容判斷種類：有 pet_*.png/outfit.json → 服裝；
                    // 有 sticker_*.png → 表情；只有 .json → 台詞包
                    val entries = repo.zipEntryNames(file).map { it.substringAfterLast('/') }
                    when {
                        entries.any { it.startsWith("pet_") && it.endsWith(".png") } ||
                            entries.contains("outfit.json") ->
                            installZipPack(file, file.name, repo.outfitsPacksDir, expectOutfit = true)
                        entries.any { it.startsWith("sticker_") && it.endsWith(".png") } ->
                            installZipPack(file, file.name, repo.stickersPacksDir, expectOutfit = false)
                        entries.isNotEmpty() && entries.all { it.endsWith(".json") } ->
                            installZipPack(file, file.name, repo.dialoguePacksDir, expectOutfit = false)
                        else -> "無法判斷這個 zip 的種類（找不到 pet_*.png / sticker_*.png / 台詞 json）"
                    }
                }
            }
            if (error == null) {
                val dest = File(repo.importDoneDir, file.name)
                if (dest.exists()) dest.delete()
                file.renameTo(dest)
                results.add("✓ ${file.name}：匯入成功")
            } else {
                results.add("✗ ${file.name}：$error")
            }
        }
        return results
    }

    // ---------- 安裝 ----------

    private fun installDialogueJson(src: File, displayName: String): String? {
        val text = try { src.readText(Charsets.UTF_8) } catch (_: Exception) { return "讀取失敗" }
        try {
            JSONObject(text) // 驗證是合法 JSON 物件
        } catch (_: Exception) {
            return "不是合法的台詞 JSON"
        }
        val safeName = sanitizeFileName(displayName)
        if (!safeName.endsWith(".json", true)) return "檔名必須以 .json 結尾"
        val dest = File(repo.dialogueLooseDir, safeName)
        return try {
            src.copyTo(dest, overwrite = true)
            null
        } catch (_: Exception) { "寫入失敗" }
    }

    private fun installZipPack(
        src: File,
        displayName: String,
        packsDir: File,
        expectOutfit: Boolean
    ): String? {
        validateZip(src)?.let { return it }
        val entries = repo.zipEntryNames(src).map { it.substringAfterLast('/') }
        if (expectOutfit && entries.none { it.startsWith("pet_") && it.endsWith(".png") }) {
            return "服裝包裡找不到 pet_*.png 動作圖"
        }
        if (!expectOutfit && packsDir == repo.stickersPacksDir &&
            entries.none { it.startsWith("sticker_") && it.endsWith(".png") }
        ) {
            return "表情包裡找不到 sticker_*.png"
        }
        val safeName = sanitizeFileName(displayName)
        if (!safeName.endsWith(".zip", true)) return "檔名必須以 .zip 結尾"
        val dest = File(packsDir, safeName)
        return try {
            src.copyTo(dest, overwrite = true)
            null
        } catch (_: Exception) { "寫入失敗" }
    }

    /** zip 安全驗證：條目只允許 .png/.json、拒絕路徑穿越、單條目與總量上限。 */
    private fun validateZip(file: File): String? {
        return try {
            ZipFile(file).use { zip ->
                var total = 0L
                val entries = zip.entries()
                var count = 0
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    count++
                    if (count > 2000) return "zip 內檔案太多"
                    val name = e.name
                    if (name.contains("..") || name.startsWith("/") || name.startsWith("\\") ||
                        name.contains(":")
                    ) {
                        return "zip 內含不安全路徑：$name"
                    }
                    if (e.isDirectory) continue
                    val lower = name.lowercase()
                    if (!lower.endsWith(".png") && !lower.endsWith(".json")) {
                        return "zip 內只允許 .png 與 .json，發現：$name"
                    }
                    if (e.size > MAX_BYTES) return "zip 內單檔超過 50MB：$name"
                    total += if (e.size > 0) e.size else 0
                    if (total > 300L * 1024 * 1024) return "zip 解壓後總量過大"
                }
                if (count == 0) return "zip 是空的"
                null
            }
        } catch (_: Exception) {
            "不是合法的 zip 檔"
        }
    }

    // ---------- 工具 ----------

    private fun sanitizeFileName(name: String): String =
        name.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fff]"), "_")
            .ifEmpty { "imported" }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
            }
        } catch (_: Exception) { null }
    }

    private fun copyUriToFile(uri: Uri, dest: File): Long? {
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(dest).use { output ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) return total // 超限交給呼叫端報錯
                        output.write(buf, 0, n)
                    }
                    total
                }
            }
        } catch (_: Exception) { null }
    }
}
