package com.photobooth.share

import android.util.Log
import com.photobooth.core.EventDates
import com.photobooth.core.PhotoboothLog.TAG
import com.photobooth.data.db.entity.EventEntity
import com.photobooth.data.frames.FrameStorage
import com.photobooth.data.repository.EventRepository
import com.photobooth.data.repository.LayoutRepository
import com.photobooth.data.settings.SettingsRepository
import com.photobooth.data.storage.EventStorage
import com.photobooth.domain.model.PhotoAspect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton

/** What importing a studio event did, for the start screen's message. */
data class StudioImport(val event: EventEntity, val collages: Int)

sealed interface EventSyncState {
    data object Idle : EventSyncState
    /** No server or booth key in the settings: the booth only knows its own events. */
    data object NotConfigured : EventSyncState
    data object Running : EventSyncState
    data class Done(val atMillis: Long, val events: Int, val warning: String? = null) : EventSyncState
    data class Failed(val message: String) : EventSyncState
}

/**
 * Brings the events prepared in the Transat admin panel onto the booth: each one becomes (or updates) a local event
 * linked by its server id, with the server's settings, layouts switched on and frames. Server events are managed
 * from the panel: their settings are overwritten at every sync; a frame set on the tablet stays until the server's
 * frame for that layout changes. The booth also publishes its layout catalog, which the panel draws templates from.
 */
@Singleton
class EventSync @Inject constructor(
    private val api: TransatShareApi,
    private val settings: SettingsRepository,
    private val events: EventRepository,
    private val layouts: LayoutRepository,
    private val frames: FrameStorage,
    private val storage: EventStorage,
    private val designs: DesignImporter,
) {
    private val _state = MutableStateFlow<EventSyncState>(EventSyncState.Idle)
    val state: StateFlow<EventSyncState> = _state
    private val mutex = Mutex()

    /** One full sync; concurrent calls wait for the running one. */
    suspend fun sync() = mutex.withLock {
        withContext(Dispatchers.IO) {
            val server = server() ?: run {
                _state.value = EventSyncState.NotConfigured
                return@withContext
            }
            _state.value = EventSyncState.Running
            try {
                api.publishLayouts(server, LayoutGeometry.catalog()).onFailure { Log.w(TAG, "EventSync: catalog not published: ${it.message}") }
                val remote = api.events(server).getOrElse {
                    Log.w(TAG, "EventSync: could not fetch events: ${it.message}")
                    _state.value = EventSyncState.Failed("Serveur Transat injoignable : ${it.message}")
                    return@withContext
                }
                val problems = remote.mapNotNull { r ->
                    try {
                        apply(server, r)
                        null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "EventSync: event ${r.id} failed: ${e.message}")
                        "${r.name} : ${e.message}"
                    }
                } + refreshStudioEvents(server)
                Log.i(TAG, "EventSync: ${remote.size} server events, ${problems.size} problems")
                _state.value = EventSyncState.Done(System.currentTimeMillis(), remote.size, problems.firstOrNull())
            } finally {
                // Cancelled (the start screen stops waiting after a while): the next sync picks up where this one was.
                if (_state.value == EventSyncState.Running) _state.value = EventSyncState.Failed("Synchronisation interrompue")
            }
        }
    }

    /**
     * Makes today's event the running one, unless the running event already takes place today. Among several
     * events of the day, one prepared in the admin panel wins, then the most recently created. Returns the event
     * selected, or null when nothing changed.
     */
    suspend fun selectToday(): EventEntity? {
        val today = EventDates.todayUtc()
        val all = events.getAll()
        if (all.firstOrNull { it.isActive }?.eventDate == today) return null
        val pick = all.filter { it.eventDate == today }
            .sortedWith(compareByDescending<EventEntity> { it.remoteId != null }.thenByDescending { it.createdAt })
            .firstOrNull() ?: return null
        events.setActive(pick.id)
        Log.i(TAG, "EventSync: today's event \"${pick.name}\" selected")
        return pick
    }

    /**
     * Brings in the event prepared on photobooth.transat.dev that [rawCode] names, with all its collages, and makes it
     * the running event. Typing the code of an event the booth already has brings it up to date.
     */
    suspend fun importByCode(rawCode: String): Result<StudioImport> = mutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                val code = DesignImporter.normalizeCode(rawCode) ?: throw IllegalArgumentException("Un code d'évènement fait 6 lettres et chiffres.")
                val server = server() ?: throw IllegalStateException("Renseigne d'abord le serveur Transat et la clé de la borne (Réglages de l'application).")
                val remote = api.eventByCode(server, code).getOrElse {
                    throw if (it is ApiException && it.code == 404) IOException("Aucun évènement n'a ce code. Vérifie-le sur photobooth.transat.dev.")
                    else if (it is ApiException && it.code == 401) IOException("Le serveur refuse la clé de la borne : vérifie-la dans les réglages.")
                    else if (it is ApiException) IOException("Le serveur Transat a répondu ${it.code}.")
                    else IOException("Serveur Transat injoignable : vérifie la connexion de la tablette.")
                }
                if (remote.designs.isEmpty()) throw IOException("« ${remote.name} » n'a encore aucun collage : ajoutes-en sur photobooth.transat.dev.")
                val event = applyStudio(remote)
                events.setActive(event.id)
                Log.i(TAG, "EventSync: studio event $code \"${remote.name}\" imported (${remote.designs.size} collages)")
                StudioImport(event.copy(isActive = true), remote.designs.size)
            }
        }
    }

    /** Keeps the events brought in with a code in step; one deleted on the server stays on the booth as it was. */
    private suspend fun refreshStudioEvents(server: TransatServer): List<String> =
        events.getAll().filter { it.remoteCode != null }.mapNotNull { local ->
            try {
                val remote = api.eventByCode(server, local.remoteCode!!).getOrElse {
                    if (it is ApiException && it.code == 404) return@mapNotNull null
                    throw it
                }
                applyStudio(remote)
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "EventSync: studio event ${local.remoteCode} failed: ${e.message}")
                "${local.name} : ${e.message}"
            }
        }

    /**
     * Makes the booth's copy of a studio event match the server's: settings, and exactly its collages (a collage
     * whose revision did not change is not downloaded again). The booth's own layouts stay switched off.
     */
    private suspend fun applyStudio(r: RemoteEvent): EventEntity {
        val local = upsertEvent(r)
        for (cfg in layouts.getForEvent(local.id)) {
            if (!cfg.layoutType.isCustom && cfg.isEnabled) layouts.setEnabled(local.id, cfg.layoutType, false)
            // A collage taken out of the event on the site leaves the booth too.
            val code = cfg.design?.code
            if (cfg.layoutType.isCustom && (code == null || r.designs.none { it.code == code })) designs.remove(local, cfg.layoutType)
        }
        val problems = r.designs.mapNotNull { d ->
            val current = layouts.getForEvent(local.id).firstOrNull { it.design?.code == d.code }
            if (current != null && current.design?.revision == d.revision) {
                if (!current.isEnabled) layouts.setEnabled(local.id, current.layoutType, true)
                return@mapNotNull null
            }
            designs.import(local, d.code, exclusive = false).exceptionOrNull()?.let { "${d.name.ifBlank { d.code }} : ${it.message}" }
        }
        if (problems.isNotEmpty() && layouts.getForEvent(local.id).none { it.isEnabled }) throw IOException(problems.first())
        problems.firstOrNull()?.let { Log.w(TAG, "EventSync: ${r.code}: $it") }
        return local
    }

    /** Creates or updates the booth's copy of a server event with the server's settings. */
    private suspend fun upsertEvent(r: RemoteEvent): EventEntity {
        val aspect = PhotoAspect.entries.firstOrNull { it.name == r.photoAspect } ?: PhotoAspect.RATIO_4_3
        val date = LocalDate.parse(r.date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val local = events.getByRemoteId(r.id)
            ?: events.createWithStorage(r.name, date, makeActive = false, photoAspect = aspect, remoteId = r.id)
        val updated = local.copy(
            name = r.name,
            eventDate = date,
            photoAspect = aspect,
            countdownSeconds = r.countdownSeconds,
            maxPrintsPerSession = r.maxPrintsPerSession,
            allowRetakes = r.allowRetakes,
            enableDigitalQRShare = r.digitalShare,
            attractSlideshow = r.attractSlideshow,
            mirrorLivePreview = r.mirrorLivePreview,
            remoteCode = r.code,
        )
        if (updated != local) events.update(updated)
        if (local.photoAspect != aspect) layouts.applyAspect(local.id, aspect)
        layouts.ensureDefaults(local.id, aspect)
        return updated
    }

    private suspend fun apply(server: TransatServer, r: RemoteEvent) {
        val aspect = PhotoAspect.entries.firstOrNull { it.name == r.photoAspect } ?: PhotoAspect.RATIO_4_3
        val date = LocalDate.parse(r.date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val existing = events.getByRemoteId(r.id)
        val local = existing ?: events.createWithStorage(r.name, date, makeActive = false, photoAspect = aspect, remoteId = r.id)
        val updated = local.copy(
            name = r.name,
            eventDate = date,
            photoAspect = aspect,
            countdownSeconds = r.countdownSeconds,
            maxPrintsPerSession = r.maxPrintsPerSession,
            allowRetakes = r.allowRetakes,
            enableDigitalQRShare = r.digitalShare,
            attractSlideshow = r.attractSlideshow,
            mirrorLivePreview = r.mirrorLivePreview,
        )
        if (updated != local) events.update(updated)
        if (local.photoAspect != aspect) layouts.applyAspect(local.id, aspect)
        layouts.ensureDefaults(local.id, aspect)

        val byType = r.layouts.associateBy { it.type }
        for (cfg in layouts.getForEvent(local.id)) {
            // Collages imported with a code are managed on the booth, never switched off by the panel.
            if (cfg.layoutType.isCustom) continue
            val remote = byType[cfg.layoutType.name]
            val on = remote?.enabled == true
            if (cfg.isEnabled != on) layouts.setEnabled(local.id, cfg.layoutType, on)
            val sha = remote?.frameSha256
            when {
                sha != null && !sha.equals(cfg.remoteFrameSha256, ignoreCase = true) -> {
                    val png = api.downloadEventFrame(server, r.id, cfg.layoutType.name, sha).getOrThrow()
                    val file = frames.importBytes(storage.subfolder(updated, EventStorage.FRAMES), cfg, png).getOrThrow()
                    frames.delete(cfg.customFramePngPath)
                    layouts.setRemoteFrame(local.id, cfg.layoutType, file.absolutePath, sha)
                }
                // Removed in the panel: the layout goes back to no frame.
                sha == null && cfg.remoteFrameSha256 != null -> {
                    frames.delete(cfg.customFramePngPath)
                    layouts.setRemoteFrame(local.id, cfg.layoutType, null, null)
                }
            }
        }
    }

    private suspend fun server(): TransatServer? {
        val s = settings.settings.first()
        if (!s.uploadConfigured) return null
        return BoothCredential.parse(s.uploadToken)?.let { TransatServer(s.uploadBaseUrl, it) }
    }
}
