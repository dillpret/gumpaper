package app.gumpaper.app.data

import app.gumpaper.store.SaveQueue

/** Why something was not done, in plain words. */
internal fun refusal(e: Throwable): String =
    if (SaveQueue.isDiskFull(e)) "Storage is full, so that could not be done and nothing was changed. Free some space on the tablet, then try again."
    else "That could not be saved, so nothing was changed. Try again."
