package app.gumpaper.store.backup

/** Why a backup or restore stopped, in the few kinds the owner can do something different about (BACKUP-05). */
enum class Problem {
    /** No connection, or it dropped: tried again by itself. */
    OFFLINE,
    /** Google is busy or answered oddly: tried again by itself. */
    BUSY,
    /** Drive needs the owner to sign in or agree again. */
    SIGN_IN,
    /** The owner's Drive has no room. */
    DRIVE_FULL,
    /** Google does not know this build of GumPaper, or its Drive access is switched off. */
    SETUP,
    /** The tablet has no room for the working copy. */
    TABLET_FULL,
    /** Work on the tablet is not saved, or the saved data fails its own check. */
    UNSAVED,
    /** A restore point is incomplete or does not match what was backed up. */
    DAMAGED,
    /** The restore point was made by a newer GumPaper (ENG-05). */
    NEWER,
    OTHER,
}

class BackupException(val problem: Problem, message: String, cause: Throwable? = null) : Exception(message, cause)

/** Thrown at a pause point when Android or the owner stops the work; what is done so far is kept. */
class BackupStopped : Exception("stopped")
