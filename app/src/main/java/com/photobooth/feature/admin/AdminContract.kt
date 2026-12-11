package com.photobooth.feature.admin

import com.photobooth.data.db.entity.EventEntity
import com.photobooth.data.db.entity.EventLayoutConfigEntity
import com.photobooth.print.PrintStatus
import com.photobooth.print.dnp.DnpLinkState
import com.photobooth.data.settings.AppSettings
import com.photobooth.diagnostics.DiagnosticsSnapshot
import com.photobooth.domain.model.LayoutType
import com.photobooth.domain.model.PhotoAspect
import com.photobooth.feature.app.CodeImportState
import com.photobooth.share.DeletionCheck
import com.photobooth.share.EventManagerState

enum class AdminTab(val title: String) {
    DASHBOARD("Dashboard"),
    EVENTS("Évènements"),
    EVENT_SETTINGS("Event settings"),
    LAYOUTS("Collages"),
}

data class EventRow(
    val event: EventEntity,
    val photoCount: Int,
    val printCount: Int,
    val folderPath: String,
)

data class SelfTestResult(
    val shotPath: String?,
    val printPath: String?,
    val printerStatus: String,
    val success: Boolean,
    val message: String,
)

sealed interface SelfTestState {
    data object Idle : SelfTestState
    data class Running(val step: String) : SelfTestState
    data class Done(val result: SelfTestResult) : SelfTestState
}

data class AdminUiState(
    val tab: AdminTab = AdminTab.DASHBOARD,
    val events: List<EventRow> = emptyList(),
    val activeEvent: EventEntity? = null,
    val layouts: List<EventLayoutConfigEntity> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val diagnostics: DiagnosticsSnapshot? = null,
    val selfTest: SelfTestState = SelfTestState.Idle,
    val printStatus: PrintStatus = PrintStatus(),
    val dnp: DnpLinkState = DnpLinkState(),
    val message: String? = null,
    /** Import, update and deletion of events (shared with the start screen). */
    val eventWork: EventManagerState = EventManagerState(),
    val import: CodeImportState = CodeImportState(),
    /** Confirmation asked before an event leaves the tablet. */
    val deletion: DeletionCheck? = null,
)

sealed interface AdminIntent {
    data class SelectTab(val tab: AdminTab) : AdminIntent
    data object RefreshEvents : AdminIntent
    data object DismissMessage : AdminIntent

    data class SwitchEvent(val eventId: String) : AdminIntent
    data class UpdateActiveEvent(val transform: (EventEntity) -> EventEntity) : AdminIntent
    data class SetPhotoAspect(val aspect: PhotoAspect) : AdminIntent

    /** Bring in an event from photobooth.transat.dev with its code. */
    data object OpenImport : AdminIntent
    data class SubmitImportCode(val code: String) : AdminIntent
    data object DismissImport : AdminIntent
    /** Take the website's latest version of one imported event, or of all of them. */
    data class RefreshEvent(val eventId: String) : AdminIntent
    data object RefreshAll : AdminIntent
    data class RequestDelete(val eventId: String) : AdminIntent
    data class ConfirmDelete(val deleteGuestFiles: Boolean) : AdminIntent
    data object DismissDelete : AdminIntent
    data object DismissEventNotice : AdminIntent

    /** Offers a collage (or, in an event not imported with a code, a built-in layout) to the guests or not. */
    data class ToggleLayout(val type: LayoutType, val enabled: Boolean) : AdminIntent

    data class SetKioskMode(val enabled: Boolean) : AdminIntent
    data class SetKeepScreenOn(val enabled: Boolean) : AdminIntent
    data class SetHideSystemBars(val enabled: Boolean) : AdminIntent

    data class SetDryRun(val enabled: Boolean) : AdminIntent
    data object ReplaceRoll : AdminIntent
    data class SetDnpOrientation(val flipVertical: Boolean, val mirror: Boolean, val portraitClockwise: Boolean) : AdminIntent
    data class PrintTestSheet(val portrait: Boolean) : AdminIntent
    data class SaveUpload(val baseUrl: String, val token: String) : AdminIntent
    data class TestUpload(val baseUrl: String, val token: String) : AdminIntent
    data class CancelPrintJob(val jobId: Long) : AdminIntent
    data object CancelAllPrintJobs : AdminIntent
    data class ChangePin(val currentPin: String, val newPin: String) : AdminIntent

    data object RunSelfTest : AdminIntent
    data object DismissSelfTest : AdminIntent
}
