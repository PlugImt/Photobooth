package com.photobooth.feature.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.photobooth.data.db.entity.EventEntity
import com.photobooth.data.repository.EventRepository
import com.photobooth.data.repository.LayoutRepository
import com.photobooth.data.settings.AppSettings
import com.photobooth.data.settings.SettingsRepository
import com.photobooth.domain.model.LayoutType
import com.photobooth.share.DeletionCheck
import com.photobooth.share.EventManager
import com.photobooth.share.EventManagerState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** EVENT_PICKER is the start screen: the operator confirms or changes the running event before guests see anything. */
enum class AppRoute { EVENT_PICKER, GUEST, ADMIN, SETTINGS }

data class AppUiState(
    val route: AppRoute = AppRoute.EVENT_PICKER,
    val pinDialogVisible: Boolean = false,
    val pinError: String? = null,
    /** Bumped after every failed attempt so the keypad clears itself. */
    val pinAttempt: Int = 0,
    val import: CodeImportState = CodeImportState(),
    /** Confirmation asked before an event leaves the tablet. */
    val deletion: DeletionCheck? = null,
)

/** Bringing in an event prepared on photobooth.transat.dev with its code. */
data class CodeImportState(
    val dialogVisible: Boolean = false,
    val running: Boolean = false,
    val error: String? = null,
)

data class GuestInfo(val eventName: String = "", val enabledLayouts: List<LayoutType> = emptyList())

sealed interface AppIntent {
    data object RequestAdmin : AppIntent
    data object DismissPin : AppIntent
    data class SubmitPin(val pin: String) : AppIntent
    data object ExitAdmin : AppIntent
    /** From the admin panel: no event runs any more, back to the start screen to pick, import or delete one. */
    data object LeaveEvent : AppIntent
    /** Second admin panel: the PIN is asked unless the admin panel is already open. */
    data object RequestSettings : AppIntent
    data object OpenSettings : AppIntent
    data object CloseSettings : AppIntent
    /** Continue with an event; any event other than the running one needs the PIN. */
    data class PickEvent(val eventId: String) : AppIntent
    /** Bring in an event from photobooth.transat.dev: the PIN, then its code. */
    data object RequestCodeImport : AppIntent
    data class SubmitImportCode(val code: String) : AppIntent
    data object DismissCodeImport : AppIntent
    /** Take the website's latest version of one imported event, or of all of them. */
    data class RefreshEvent(val eventId: String) : AppIntent
    data object RefreshAll : AppIntent
    /** Delete an event from the tablet: the PIN, then a confirmation. */
    data class RequestDelete(val eventId: String) : AppIntent
    data class ConfirmDelete(val deleteGuestFiles: Boolean) : AppIntent
    data object DismissDelete : AppIntent
    data object DismissNotice : AppIntent
}

private sealed interface PendingAction {
    data object OpenAdmin : PendingAction
    data object OpenSettings : PendingAction
    data class Pick(val eventId: String) : PendingAction
    data object ImportCode : PendingAction
    data class Delete(val eventId: String) : PendingAction
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AppViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val events: EventRepository,
    layouts: LayoutRepository,
    private val eventManager: EventManager,
) : ViewModel() {

    private val _state = MutableStateFlow(AppUiState())
    val state: StateFlow<AppUiState> = _state.asStateFlow()

    val settings: StateFlow<AppSettings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    val eventList: StateFlow<List<EventEntity>> = events.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val guestInfo: StateFlow<GuestInfo> = events.observeActive()
        .flatMapLatest { event ->
            if (event == null) flowOf(GuestInfo())
            else layouts.observeEnabledForEvent(event.id).map { list -> GuestInfo(event.name, list.map { it.layoutType }) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GuestInfo())

    val eventWork: StateFlow<EventManagerState> = eventManager.state

    init {
        viewModelScope.launch {
            // Imported events are brought up to date first, then today's event becomes the running one by default.
            if (events.getAll().any { it.remoteCode != null }) withTimeoutOrNull(STARTUP_SYNC_MS) { eventManager.refreshAll() }
            eventManager.selectToday()
            // A kiosk that starts on its own (after a reboot, on Home) opens straight on the guest screen of the
            // running event; the operator changes event from the admin panel.
            if (settingsRepository.settings.first().kioskModeEnabled && events.getActive() != null) {
                _state.update { if (it.route == AppRoute.EVENT_PICKER) it.copy(route = AppRoute.GUEST) else it }
            }
        }
    }

    private var pending: PendingAction = PendingAction.OpenAdmin
    /** The PIN was given (or the admin panel left for the start screen): start-screen actions do not ask it again until guests are back. */
    private var unlocked = false
    private var settingsReturnTo = AppRoute.EVENT_PICKER
    private var failedAttempts = 0
    private var lockedUntil = 0L

    fun onIntent(intent: AppIntent) {
        when (intent) {
            AppIntent.RequestAdmin -> askPin(PendingAction.OpenAdmin)
            is AppIntent.PickEvent -> viewModelScope.launch {
                if (events.getActive()?.id == intent.eventId) toGuests()
                else askPin(PendingAction.Pick(intent.eventId))
            }
            AppIntent.LeaveEvent -> viewModelScope.launch {
                events.clearActive()
                unlocked = true
                _state.update { it.copy(route = AppRoute.EVENT_PICKER) }
            }
            AppIntent.RequestCodeImport -> askPin(PendingAction.ImportCode)
            is AppIntent.SubmitImportCode -> importCode(intent.code)
            AppIntent.DismissCodeImport -> _state.update { if (it.import.running) it else it.copy(import = CodeImportState()) }
            is AppIntent.RefreshEvent -> viewModelScope.launch { eventManager.refresh(intent.eventId) }
            AppIntent.RefreshAll -> viewModelScope.launch { eventManager.refreshAll() }
            is AppIntent.RequestDelete -> askPin(PendingAction.Delete(intent.eventId))
            is AppIntent.ConfirmDelete -> {
                val target = _state.value.deletion ?: return
                _state.update { it.copy(deletion = null) }
                viewModelScope.launch { eventManager.delete(target.eventId, intent.deleteGuestFiles) }
            }
            AppIntent.DismissDelete -> _state.update { it.copy(deletion = null) }
            AppIntent.DismissNotice -> eventManager.dismissNotice()
            AppIntent.DismissPin -> _state.update { it.copy(pinDialogVisible = false, pinError = null) }
            AppIntent.RequestSettings -> askPin(PendingAction.OpenSettings)
            AppIntent.OpenSettings -> openSettings(AppRoute.ADMIN)
            AppIntent.CloseSettings -> _state.update { it.copy(route = settingsReturnTo) }
            AppIntent.ExitAdmin -> viewModelScope.launch {
                // Without a running event there is no guest screen to go back to.
                if (events.getActive() != null) toGuests() else _state.update { it.copy(route = AppRoute.EVENT_PICKER) }
            }
            is AppIntent.SubmitPin -> submit(intent.pin)
        }
    }

    private fun toGuests() {
        unlocked = false
        _state.update { it.copy(route = AppRoute.GUEST) }
    }

    private fun importCode(code: String) {
        if (_state.value.import.running) return
        _state.update { it.copy(import = it.import.copy(running = true, error = null)) }
        viewModelScope.launch {
            eventManager.importByCode(code, activate = true).fold(
                onSuccess = { _state.update { it.copy(import = CodeImportState()) } },
                onFailure = { e -> _state.update { it.copy(import = it.import.copy(running = false, error = e.message ?: "Import impossible.")) } },
            )
        }
    }

    private fun openSettings(from: AppRoute) {
        settingsReturnTo = from
        _state.update { it.copy(route = AppRoute.SETTINGS) }
    }

    private fun askPin(action: PendingAction) {
        // Opening the admin panel always asks: it is the guests' way out of the booth.
        if (unlocked && action != PendingAction.OpenAdmin) {
            viewModelScope.launch { perform(action) }
            return
        }
        pending = action
        _state.update { it.copy(pinDialogVisible = true, pinError = null) }
    }

    private fun submit(pin: String) {
        val now = System.currentTimeMillis()
        if (now < lockedUntil) {
            val seconds = (lockedUntil - now + 999) / 1000
            _state.update { it.copy(pinError = "Too many attempts. Try again in ${seconds}s", pinAttempt = it.pinAttempt + 1) }
            return
        }
        viewModelScope.launch {
            if (settingsRepository.verifyAdminPin(pin)) {
                failedAttempts = 0
                if (_state.value.route == AppRoute.EVENT_PICKER) unlocked = true
                _state.update { it.copy(pinDialogVisible = false, pinError = null) }
                perform(pending)
            } else {
                failedAttempts++
                if (failedAttempts >= MAX_ATTEMPTS) {
                    failedAttempts = 0
                    lockedUntil = System.currentTimeMillis() + LOCKOUT_MS
                }
                val message = if (lockedUntil > System.currentTimeMillis()) "Too many attempts. Locked for ${LOCKOUT_MS / 1000}s" else "Incorrect PIN"
                _state.update { it.copy(pinError = message, pinAttempt = it.pinAttempt + 1) }
            }
        }
    }

    private suspend fun perform(action: PendingAction) {
        when (action) {
            PendingAction.OpenAdmin -> _state.update { it.copy(route = AppRoute.ADMIN) }
            PendingAction.OpenSettings -> openSettings(AppRoute.EVENT_PICKER)
            is PendingAction.Pick -> {
                events.setActive(action.eventId)
                toGuests()
            }
            PendingAction.ImportCode -> _state.update { it.copy(import = CodeImportState(dialogVisible = true)) }
            is PendingAction.Delete -> eventManager.deletionCheck(action.eventId)?.let { check -> _state.update { it.copy(deletion = check) } }
        }
    }

    private companion object {
        const val MAX_ATTEMPTS = 5
        const val LOCKOUT_MS = 30_000L
        /** A booth without network still starts, on the events it already has. */
        const val STARTUP_SYNC_MS = 15_000L
    }
}
