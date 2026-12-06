package com.photobooth.share

import android.util.Log
import com.photobooth.core.PhotoboothLog.TAG
import com.photobooth.data.db.entity.EventEntity
import com.photobooth.data.repository.LayoutRepository
import com.photobooth.data.settings.SettingsRepository
import com.photobooth.data.storage.EventStorage
import com.photobooth.domain.model.CustomDesign
import com.photobooth.domain.model.DesignLayer
import com.photobooth.domain.model.LayoutType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** What an import did, for the admin panel's message. */
data class DesignImport(val type: LayoutType, val name: String, val photoCount: Int, val updated: Boolean)

/**
 * Brings a collage designed on photobooth.transat.dev into the running event, from the 6-character code typed in
 * the admin panel: whoever can open the panel may use any design, with no review. Typing the code of a collage the
 * event already holds fetches its latest version.
 */
@Singleton
class DesignImporter @Inject constructor(
    private val api: TransatShareApi,
    private val settings: SettingsRepository,
    private val layouts: LayoutRepository,
    private val storage: EventStorage,
) {
    suspend fun import(event: EventEntity, rawCode: String, exclusive: Boolean): Result<DesignImport> = withContext(Dispatchers.IO) {
        runCatching {
            val code = normalizeCode(rawCode) ?: throw IllegalArgumentException("Un code de collage fait 6 lettres et chiffres.")
            val server = server() ?: throw IllegalStateException("Renseigne d'abord le serveur Transat et la clé de la borne (onglet Paramètres).")
            val json = api.design(server, code).getOrElse { throw friendly(it) }
            val framesDir = storage.subfolder(event, EventStorage.FRAMES).also { it.mkdirs() }
            val written = mutableListOf<File>()
            try {
                val design = parse(json, code) { assetId, sha, mime ->
                    val bytes = api.designAsset(server, code, assetId, sha).getOrElse { throw friendly(it) }
                    val ext = if (mime == "image/jpeg") "jpg" else "png"
                    File(framesDir, "design_${code}_${assetId}.$ext").also {
                        it.writeBytes(bytes)
                        written += it
                    }.absolutePath
                }
                val updated = layouts.getForEvent(event.id).any { it.design?.code == code }
                val (type, replaced) = layouts.applyDesign(event.id, design, exclusive)
                replaced.forEach { File(it).delete() }
                Log.i(TAG, "DesignImporter: $code r${design.revision} \"${design.name}\" -> $type (${design.layers.size} layers)")
                DesignImport(type, design.name, design.photoLayers.mapNotNull { it.shot }.distinct().size, updated)
            } catch (t: Throwable) {
                // Pictures of an older version share their names: only those of a failed import that are new go.
                written.filterNot { f -> layouts.getForEvent(event.id).any { it.design?.files()?.contains(f.absolutePath) == true } }
                    .forEach { it.delete() }
                throw t
            }
        }
    }

    /** Takes an imported collage out of the event, with its pictures. */
    suspend fun remove(event: EventEntity, type: LayoutType) = withContext(Dispatchers.IO) {
        layouts.removeDesign(event.id, type).forEach { File(it).delete() }
    }

    private fun friendly(t: Throwable): Throwable = when {
        t is ApiException && t.code == 404 -> IOException("Aucun collage n'a ce code (ou il a été supprimé). Vérifie-le sur photobooth.transat.dev.")
        t is ApiException && t.code == 400 && t.message.orEmpty().contains("no photo") ->
            IOException("Ce collage n'a aucune photo : ajoute-en au moins une sur photobooth.transat.dev.")
        t is ApiException && t.code == 400 && t.message.orEmpty().contains("numbered") ->
            IOException("Il manque un numéro de photo dans ce collage : corrige-le sur photobooth.transat.dev.")
        t is ApiException && t.code == 401 -> IOException("Le serveur refuse la clé de la borne : vérifie-la dans les paramètres.")
        t is ApiException -> IOException("Le serveur Transat a répondu ${t.code}.")
        t is IOException -> IOException("Serveur Transat injoignable : vérifie la connexion de la tablette.")
        else -> t
    }

    private suspend fun server(): TransatServer? {
        val s = settings.settings.first()
        if (!s.uploadConfigured) return null
        return BoothCredential.parse(s.uploadToken)?.let { TransatServer(s.uploadBaseUrl, it) }
    }

    companion object {
        private val COLOR = Regex("^#[0-9a-fA-F]{6}$")
        private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

        /**
         * Reads the server's answer for a code; [download] stores one picture and returns its path. Hidden layers and
         * texts not drawn yet are left out.
         */
        internal fun parse(json: JSONObject, code: String, download: (assetId: String, sha: String, mime: String) -> String): CustomDesign {
            val doc = json.getJSONObject("document")
            val assets = json.optJSONArray("assets")
            val known = HashMap<String, Pair<String, String>>()
            if (assets != null) for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                known[a.getString("id")] = a.getString("sha256") to a.optString("mime", "image/png")
            }
            val paths = HashMap<String, String>()
            fun file(assetId: String): String? {
                val (sha, mime) = known[assetId] ?: return null
                return paths.getOrPut(assetId) { download(assetId, sha, mime) }
            }

            val background = doc.optJSONObject("background")
            val list = doc.getJSONArray("layers")
            val layers = (0 until list.length()).mapNotNull { i ->
                val l = list.getJSONObject(i)
                val kind = l.getString("kind")
                if (kind != DesignLayer.KIND_PHOTO && l.optBoolean("hidden")) return@mapNotNull null
                val base = DesignLayer(
                    kind = DesignLayer.KIND_PHOTO,
                    x = l.getDouble("x").toFloat(),
                    y = l.getDouble("y").toFloat(),
                    w = l.getDouble("w").toFloat(),
                    h = l.getDouble("h").toFloat(),
                    rotation = l.optDouble("rotation", 0.0).toFloat(),
                    opacity = l.optDouble("opacity", 1.0).toFloat().coerceIn(0f, 1f),
                )
                when (kind) {
                    DesignLayer.KIND_PHOTO -> base.copy(shot = l.getInt("shot"))
                    // Texts come drawn as pictures; one not drawn yet is skipped.
                    else -> l.optString("asset").takeIf { it.isNotEmpty() }?.let(::file)?.let { base.copy(kind = DesignLayer.KIND_IMAGE, imagePath = it) }
                }
            }
            if (layers.none { it.isPhoto }) throw IOException("Ce collage n'a aucune photo.")
            return CustomDesign(
                code = code,
                name = json.optString("name").ifBlank { "Collage $code" },
                revision = json.optInt("revision", 1),
                width = doc.getInt("width"),
                height = doc.getInt("height"),
                backgroundColorHex = background?.optString("color")?.takeIf { COLOR.matches(it) } ?: "#FFFFFF",
                backgroundImagePath = background?.optString("asset")?.takeIf { it.isNotEmpty() }?.let(::file),
                layers = layers,
            )
        }

        /** Reads a code as typed: case, spaces and dashes do not matter. */
        fun normalizeCode(raw: String): String? {
            val code = raw.uppercase().filterNot { it.isWhitespace() || it == '-' }
            return code.takeIf { it.length == 6 && it.all { c -> c in ALPHABET } }
        }
    }
}
