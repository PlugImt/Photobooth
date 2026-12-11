package com.photobooth.share

import android.util.Log
import com.photobooth.core.EventDates
import com.photobooth.core.PhotoboothLog.TAG
import com.photobooth.data.db.entity.EventEntity
import com.photobooth.data.repository.EventRepository
import com.photobooth.data.repository.LayoutRepository
import com.photobooth.data.repository.PrintQueueRepository
import com.photobooth.data.settings.SettingsRepository
import com.photobooth.data.storage.EventStorage
import com.photobooth.domain.model.LayoutType
import com.photobooth.domain.model.PhotoAspect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton

/** What importing an event did. [updated]: the booth already had it, it was brought up to date instead. */
data class EventImport(val event: EventEntity, val collages: Int, val updated: Boolean)

/** What updating one event changed. */
data class RefreshResult(
    val added: Int = 0,
    val updated: Int = 0,
    val removed: Int = 0,
    val settingsChanged: Boolean = false,
    /** Collages that could not be downloaded, with why; the previous version (if any) stays. */
    val failed: List<String> = emptyList(),
) {
    val changed: Boolean get() = added + updated + removed > 0 || settingsChanged

    /** One French sentence for the operator. */
    fun summary(eventName: String): String {
        val parts = buildList {
            if (added > 0) add("$added collage${plural(added)} ajouté${plural(added)}")
            if (updated > 0) add("$updated mis à jour")
            if (removed > 0) add("$removed retiré${plural(removed)}")
            if (settingsChanged && added + updated + removed == 0) add("réglages mis à jour")
        }
        val head = if (parts.isEmpty()) "« $eventName » est déjà à jour" else "« $eventName » : ${parts.joinToString(", ")}"
        return head + if (failed.isEmpty()) "." else ". Problème : ${failed.first()}"
    }

    private fun plural(n: Int) = if (n > 1) "s" else ""
}

/** A collage the booth holds for an event: the layout it fills and which version of which design. */
data class LocalCollage(val type: LayoutType, val code: String?, val revision: Int?)

/** How to bring an event's collages in step with the website. */
data class CollagePlan(
    val toAdd: List<RemoteDesign>,
    val toUpdate: List<RemoteDesign>,
    val toRemove: List<LayoutType>,
    val upToDate: List<LayoutType>,
)

/** Whether an event can leave the tablet now, and what it holds. */
data class DeletionCheck(
    val eventId: String,
    val eventName: String,
    /** Prints of the event still waiting for the printer: deleting would lose them. */
    val pendingPrints: Int,
    /** Pictures of the event still going up to the online gallery. */
    val uploading: Boolean,
    /** Guest photos, montages and prints in the event folder. */
    val guestFiles: Int,
    val isActive: Boolean,
) {
    val blocked: Boolean get() = pendingPrints > 0 || uploading

    /** Why it cannot be deleted now, in French; null when it can. */
    val blocker: String?
        get() = when {
            pendingPrints > 0 -> "$pendingPrints impression${if (pendingPrints > 1) "s" else ""} de cet évènement " +
                "${if (pendingPrints > 1) "attendent" else "attend"} encore l'imprimante. Attends la fin de l'impression ou annule-les " +
                "dans le Tableau de bord avant de supprimer l'évènement."
            uploading -> "Des photos de cet évènement sont en cours d'envoi vers la galerie en ligne. Réessaie dans une minute."
            else -> null
        }
}

/** Progress and outcome of event work, for the start screen and the admin panel. */
data class EventManagerState(
    /** What is running ("Mise à jour de « Mariage »…"), or null. */
    val running: String? = null,
    /** The event being worked on; null while several (or none yet) are. */
    val runningEventId: String? = null,
    /** Last problem per event id, until it is updated successfully. */
    val errors: Map<String, String> = emptyMap(),
    /** Outcome of the last action, until the next one starts. */
    val notice: Notice? = null,
) {
    val busy: Boolean get() = running != null
}

data class Notice(val text: String, val isError: Boolean)

/**
 * Everything about the events the booth holds. The only way in is the event code shown on photobooth.transat.dev:
 * the event arrives with its settings and all its collages. An imported event can be updated at any time (one by
 * one or all together): settings are taken again, and only collages added, removed or changed on the site (new
 * revision) are downloaded or deleted. An event can be deleted from the tablet, but never while its prints or uploads
 * are still pending.
 */
@Singleton
class EventManager @Inject constructor(
    private val api: TransatShareApi,
    private val settings: SettingsRepository,
    private val events: EventRepository,
    private val layouts: LayoutRepository,
    private val designs: DesignImporter,
    private val storage: EventStorage,
    private val printQueue: PrintQueueRepository,
    private val uploads: UploadManager,
) {
    private val _state = MutableStateFlow(EventManagerState())
    val state: StateFlow<EventManagerState> = _state
    private val mutex = Mutex()

    /** Brings in the event a code names, or updates it when the booth already has it. [activate] makes it the running one. */
    suspend fun importByCode(rawCode: String, activate: Boolean): Result<EventImport> = work("Import de l'évènement…", null) {
        val code = DesignImporter.normalizeCode(rawCode)
            ?: throw IllegalArgumentException("Un code d'évènement fait 6 lettres et chiffres (sans 0, 1, I ni O).")
        val server = server()
        val remote = fetch(server, code, missing = "Code introuvable : aucun évènement n'a le code ${pretty(code)} sur photobooth.transat.dev. Vérifie-le sur la page de l'évènement.")
        if (remote.designs.isEmpty()) {
            throw IOException("« ${remote.name} » n'a encore aucun collage : ajoutes-en sur photobooth.transat.dev puis réessaie.")
        }
        val known = findLocal(remote, code) != null
        val (event, result) = apply(remote, code)
        if (result.failed.isNotEmpty() && layouts.getForEvent(event.id).none { it.layoutType.isCustom }) {
            // Nothing usable arrived: do not leave an empty event behind.
            if (!known) deleteRecord(event, keepGuestFiles = false)
            throw IOException(result.failed.first())
        }
        if (activate) events.setActive(event.id)
        val count = layouts.getForEvent(event.id).count { it.layoutType.isCustom }
        Log.i(TAG, "EventManager: event $code \"${remote.name}\" imported ($count collages, known=$known)")
        val text = if (known) result.summary(event.name) else "« ${event.name} » est importé avec $count collage${if (count > 1) "s" else ""}." +
            (result.failed.firstOrNull()?.let { " Problème : $it" } ?: "")
        notify(event.id, text, result.failed.isNotEmpty())
        EventImport(event, count, known)
    }

    /** Takes the website's latest version of one imported event. */
    suspend fun refresh(eventId: String): Result<RefreshResult> {
        val event = events.getById(eventId) ?: return Result.failure(IllegalStateException("Évènement introuvable."))
        return work("Mise à jour de « ${event.name} »…", eventId) { refreshOne(server(), event) }
    }

    /** Updates every imported event; one failing does not stop the others. Returns how many could not be updated. */
    suspend fun refreshAll(): Result<Int> = work("Mise à jour des évènements…", null) {
        val imported = events.getAll().filter { it.remoteCode != null }
        if (imported.isEmpty()) {
            notify(null, "Aucun évènement importé à mettre à jour.", false)
            return@work 0
        }
        val server = server()
        var failures = 0
        val changes = mutableListOf<String>()
        for (event in imported) {
            try {
                val r = refreshOne(server, event, announce = false)
                if (r.failed.isNotEmpty()) failures++
                if (r.changed || r.failed.isNotEmpty()) changes += r.summary(event.name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures++
                changes += "« ${event.name} » : ${friendly(e).message}"
                // Without network every event fails the same way: no use trying the others.
                if (friendly(e).message == NO_NETWORK) break
            }
        }
        val text = when {
            changes.isEmpty() -> "Tous les évènements sont à jour (${EventDates.formatTime(System.currentTimeMillis())})."
            else -> changes.joinToString("\n")
        }
        notify(null, text, failures > 0)
        failures
    }

    /** What deleting [eventId] would involve; null if it no longer exists. */
    suspend fun deletionCheck(eventId: String): DeletionCheck? = withContext(Dispatchers.IO) {
        val event = events.getById(eventId) ?: return@withContext null
        DeletionCheck(
            eventId = event.id,
            eventName = event.name,
            pendingPrints = printQueue.pendingForEvent(event.id),
            uploading = uploads.isBusyFor(event.id),
            guestFiles = storage.countGuestFiles(event),
            isActive = event.isActive,
        )
    }

    /**
     * Deletes an event from the tablet: its record, collages and their pictures. The guests' photos stay in the event
     * folder unless [deleteGuestFiles]. Refused while prints or uploads of the event are pending.
     */
    suspend fun delete(eventId: String, deleteGuestFiles: Boolean): Result<Unit> = work("Suppression…", eventId) {
        val event = events.getById(eventId) ?: return@work
        val check = deletionCheck(eventId) ?: return@work
        check.blocker?.let { throw IllegalStateException(it) }
        deleteRecord(event, keepGuestFiles = !deleteGuestFiles && check.guestFiles > 0)
        _state.update { it.copy(errors = it.errors - eventId) }
        val kept = if (!deleteGuestFiles && check.guestFiles > 0) " Les photos restent dans ${storage.directoryOf(event).absolutePath}." else ""
        notify(null, "« ${event.name} » est supprimé de la tablette.$kept", false)
        Log.i(TAG, "EventManager: event ${event.id} \"${event.name}\" deleted (guest files deleted=$deleteGuestFiles, count=${check.guestFiles})")
    }

    /**
     * Makes today's event the running one, unless the running event already takes place today. Among several events
     * of the day, an imported one wins, then the most recently created. Returns the event selected, or null.
     */
    suspend fun selectToday(): EventEntity? {
        val today = EventDates.todayUtc()
        val all = events.getAll()
        if (all.firstOrNull { it.isActive }?.eventDate == today) return null
        val pick = all.filter { it.eventDate == today }
            .sortedWith(compareByDescending<EventEntity> { it.remoteCode != null }.thenByDescending { it.createdAt })
            .firstOrNull() ?: return null
        events.setActive(pick.id)
        Log.i(TAG, "EventManager: today's event \"${pick.name}\" selected")
        return pick
    }

    fun dismissNotice() = _state.update { it.copy(notice = null) }

    // ---- Implementation ------------------------------------------------------------------------

    private suspend fun refreshOne(server: TransatServer, event: EventEntity, announce: Boolean = true): RefreshResult {
        val code = event.remoteCode
            ?: throw IllegalStateException("« ${event.name} » n'a pas été importé avec un code : il ne peut pas être mis à jour.")
        val remote = try {
            fetch(server, code, missing = "Cet évènement n'existe plus sur photobooth.transat.dev (ou son code a changé). La tablette garde sa dernière version.")
        } catch (e: Exception) {
            if (e !is CancellationException) _state.update { it.copy(errors = it.errors + (event.id to (friendly(e).message ?: "Erreur"))) }
            throw e
        }
        val (updated, result) = apply(remote, code)
        if (remote.designs.isEmpty()) {
            _state.update { it.copy(errors = it.errors + (event.id to "Cet évènement n'a plus aucun collage sur photobooth.transat.dev.")) }
        }
        if (announce) notify(event.id, result.summary(updated.name), result.failed.isNotEmpty())
        else if (result.failed.isNotEmpty()) _state.update { it.copy(errors = it.errors + (event.id to result.failed.first())) }
        return result
    }

    /** Makes the booth's copy of an event match the website: settings, then exactly its collages. */
    private suspend fun apply(r: RemoteEvent, code: String): Pair<EventEntity, RefreshResult> {
        val (local, settingsChanged) = upsertEvent(r, code)
        val configs = layouts.getForEvent(local.id)
        // An imported event offers only its collages.
        configs.filter { !it.layoutType.isCustom && it.isEnabled }.forEach { layouts.setEnabled(local.id, it.layoutType, false) }
        val plan = planCollages(configs.filter { it.layoutType.isCustom }.map { LocalCollage(it.layoutType, it.design?.code, it.design?.revision) }, r.designs)
        plan.toRemove.forEach { designs.remove(local, it) }
        val failed = mutableListOf<String>()
        var added = 0
        var updated = 0
        for (d in plan.toAdd + plan.toUpdate) {
            val error = designs.download(local, d.code).exceptionOrNull()
            when {
                error != null -> failed += "${d.name.ifBlank { d.code }} : ${error.message}"
                d in plan.toAdd -> added++
                else -> updated++
            }
        }
        val now = System.currentTimeMillis()
        events.markSynced(local.id, now)
        val synced = local.copy(lastSyncedAt = now)
        if (failed.isEmpty() && r.designs.isNotEmpty()) _state.update { it.copy(errors = it.errors - local.id) }
        failed.firstOrNull()?.let { Log.w(TAG, "EventManager: $code: $it") }
        return synced to RefreshResult(added, updated, plan.toRemove.size, settingsChanged, failed)
    }

    /** Creates or updates the booth's copy of an event with the website's settings; tells whether they changed. */
    private suspend fun upsertEvent(r: RemoteEvent, code: String): Pair<EventEntity, Boolean> {
        val aspect = PhotoAspect.entries.firstOrNull { it.name == r.photoAspect } ?: PhotoAspect.RATIO_4_3
        val existing = findLocal(r, code)
        val date = runCatching { LocalDate.parse(r.date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()
            ?: existing?.eventDate ?: EventDates.todayUtc()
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
            remoteId = r.id,
            remoteCode = code,
        )
        if (updated != local) events.update(updated)
        if (local.photoAspect != aspect) layouts.applyAspect(local.id, aspect)
        layouts.ensureDefaults(local.id, aspect)
        return updated to (existing != null && updated != existing)
    }

    private suspend fun findLocal(r: RemoteEvent, code: String): EventEntity? =
        events.getAll().let { all -> all.firstOrNull { it.remoteCode == code } ?: all.firstOrNull { it.remoteId == r.id } }

    private suspend fun deleteRecord(event: EventEntity, keepGuestFiles: Boolean) {
        // Prints of the event leave the database with it: the paper counter must not believe the roll got them back.
        val printed = printQueue.printedForEvent(event.id)
        if (printed > 0) settings.setRollBaseline(settings.settings.first().rollBaselinePrints - printed)
        events.delete(event.id)
        withContext(Dispatchers.IO) { storage.deleteEventFiles(event, keepGuestFiles) }
    }

    private fun fetch(server: TransatServer, code: String, missing: String): RemoteEvent =
        api.eventByCode(server, code).getOrElse { throw if (it is ApiException && it.code == 404) IOException(missing) else friendly(it) }

    private suspend fun server(): TransatServer {
        val s = settings.settings.first()
        if (!s.uploadConfigured) throw IllegalStateException(NOT_CONFIGURED)
        val credential = BoothCredential.parse(s.uploadToken)
            ?: throw IllegalStateException("La clé de la borne est mal formée : corrige-la dans les Réglages de l'application.")
        return TransatServer(s.uploadBaseUrl, credential)
    }

    private fun notify(eventId: String?, text: String, isError: Boolean) {
        _state.update { it.copy(notice = Notice(text, isError)) }
        if (eventId != null && !isError) _state.update { it.copy(errors = it.errors - eventId) }
    }

    /** Runs one piece of work at a time, with its progress in [state] and its failure as a notice. */
    private suspend fun <T> work(label: String, eventId: String?, block: suspend () -> T): Result<T> = mutex.withLock {
        _state.update { it.copy(running = label, runningEventId = eventId, notice = null) }
        try {
            withContext(Dispatchers.IO) {
                try {
                    Result.success(block())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "EventManager: $label failed: ${e.message}")
                    val f = friendly(e)
                    _state.update { it.copy(notice = Notice(f.message ?: "Erreur inconnue.", true)) }
                    Result.failure(f)
                }
            }
        } finally {
            _state.update { it.copy(running = null, runningEventId = null) }
        }
    }

    companion object {
        const val NOT_CONFIGURED = "Serveur Transat non configuré : renseigne l'adresse du serveur et la clé de la borne dans les Réglages de l'application."
        const val NO_NETWORK = "Pas de connexion au serveur Transat : vérifie le Wi-Fi ou les données de la tablette, puis réessaie."

        /** "ABC DEF", as the website shows codes. */
        fun pretty(code: String) = "${code.take(3)} ${code.drop(3)}"

        /** Turns a technical failure into what the operator can act on, in French. */
        fun friendly(t: Throwable): Throwable = when {
            t is ApiException && t.code == 401 -> IOException("Le serveur Transat refuse la clé de la borne : vérifie-la dans les Réglages de l'application.")
            t is ApiException && t.code == 403 -> IOException("Le serveur Transat refuse l'accès à cet évènement.")
            t is ApiException && t.code == 404 -> IOException("Introuvable sur photobooth.transat.dev.")
            t is ApiException && t.retryable -> IOException("Le serveur Transat est momentanément indisponible (${t.code}). Réessaie dans un instant.")
            t is ApiException -> IOException("Le serveur Transat a répondu ${t.code}.")
            // Our own messages are already readable.
            t is IOException && t.javaClass == IOException::class.java -> t
            t is IOException -> IOException(NO_NETWORK)
            else -> t
        }

        /**
         * Compares the collages the booth holds with the website's: new codes are added, a different revision is
         * downloaded again, codes gone from the site (and layouts with no design) are removed, the rest is untouched.
         */
        fun planCollages(local: List<LocalCollage>, remote: List<RemoteDesign>): CollagePlan {
            val byCode = local.filter { it.code != null }.associateBy { it.code }
            val wanted = remote.distinctBy { it.code }
            return CollagePlan(
                toAdd = wanted.filter { it.code !in byCode },
                toUpdate = wanted.filter { d -> byCode[d.code]?.let { it.revision != d.revision } == true },
                toRemove = local.filter { l -> l.code == null || wanted.none { it.code == l.code } }.map { it.type },
                upToDate = local.filter { l -> wanted.any { it.code == l.code && it.revision == l.revision } }.map { it.type },
            )
        }
    }
}
