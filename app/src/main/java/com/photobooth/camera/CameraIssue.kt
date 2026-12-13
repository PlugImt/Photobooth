package com.photobooth.camera

import java.io.IOException

/**
 * Why an external camera is not usable, each with what the operator must do on site (French, shown on screen).
 * Kept apart from the technical message, which goes to the log.
 */
enum class CameraIssue(val action: String) {
    USB_PERMISSION(
        "Autorisez l'accès USB : débranchez puis rebranchez le câble de l'appareil et touchez « OK » " +
            "(cochez « Toujours ouvrir » si proposé).",
    ),
    HELD_BY_OTHER_APP(
        "L'appareil est occupé par une autre application (Canon Camera Connect, EOS Utility, Galerie…) : " +
            "fermez-la puis débranchez/rebranchez le câble USB.",
    ),
    NOT_RESPONDING(
        "L'appareil ne répond pas : vérifiez qu'il est allumé (ON), appuyez à mi-course sur le déclencheur pour le " +
            "réveiller et désactivez l'arrêt auto (Menu › Arrêt auto › Désactivé). Sinon éteignez/rallumez-le.",
    ),
    CAMERA_BUSY(
        "L'appareil est occupé : quittez le menu ou la lecture des photos sur l'appareil " +
            "(appui à mi-course sur le déclencheur).",
    ),
    MOVIE_MODE("L'appareil est en mode vidéo : mettez la molette sur un mode photo (M, Av, Tv ou P)."),
    NO_PTP(
        "Appareil Canon branché sans mode photo USB : désactivez le Wi-Fi/Bluetooth de l'appareil " +
            "et le mode webcam, puis débranchez/rebranchez.",
    ),
    SESSION_FAILED("Connexion refusée par l'appareil : éteignez-le, rallumez-le, puis débranchez/rebranchez le câble USB."),
    LOST(
        "Appareil photo déconnecté : vérifiez qu'il est allumé, que la batterie n'est pas vide, que l'arrêt auto est " +
            "désactivé et que le câble/hub USB est bien branché.",
    ),
    SHUTTER_REFUSED(
        "L'appareil refuse de déclencher : mettez la molette sur M, Av, Tv ou P, vérifiez la mise au point " +
            "(objectif en MF si la scène est sombre) et la batterie.",
    ),
}

/** Connection failure that knows what the operator should do about it. */
class CameraSetupException(val issue: CameraIssue, message: String, cause: Throwable? = null) : IOException(message, cause)

/** Issue carried by [t] or its causes, if any. */
fun issueOf(t: Throwable?): CameraIssue? {
    var e = t
    while (e != null) {
        if (e is CameraSetupException) return e.issue
        e = e.cause
    }
    return null
}
