package app.gumpaper.store.backup

/** Why a backup or restore stopped, in the few kinds the owner can do something different about (BACKUP-05). */
enum class Problem {
    /** The daily file was deleted or moved, or GumPaper may not write to it any more. */
    GONE,
    /** The place it is kept did not take the whole file: tried again by itself. */
    PLACE,
    /** The tablet has no room for the working copy. */
    TABLET_FULL,
    /** Work on the tablet is not saved. */
    UNSAVED,
    /** The bag on the tablet is itself damaged: the older backup must stay as it is. */
    BAG_DAMAGED,
    /** The daily file holds a different bag from the one in use, and may be all that is left of it. */
    OTHER_BAG,
    /** The file is not a GumPaper backup, or not all of one. */
    DAMAGED,
    /** The backup was made by a newer GumPaper (ENG-05). */
    NEWER,
    OTHER,
}

class BackupException(val problem: Problem, message: String, cause: Throwable? = null) : Exception(message, cause)

/** Thrown at a pause point when Android or the owner stops the work. */
class BackupStopped : Exception("stopped")
