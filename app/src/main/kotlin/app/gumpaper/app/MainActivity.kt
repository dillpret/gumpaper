package app.gumpaper.app

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView
import app.gumpaper.BuildConfig

/**
 * Placeholder until the study screen is built (after the mockup critique). It only proves the
 * build installs and starts.
 */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(
            TextView(this).apply {
                text = "GumPaper groundwork build ${BuildConfig.VERSION_NAME} (${BuildConfig.COMMIT})"
                gravity = Gravity.CENTER
                textSize = 20f
            },
        )
    }
}
