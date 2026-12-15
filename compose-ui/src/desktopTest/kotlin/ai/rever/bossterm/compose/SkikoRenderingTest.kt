package ai.rever.bossterm.compose

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.registerSkikoComposeImplementation

/** Headless tests construct text and graphics objects before any Compose window exists. */
@OptIn(InternalComposeUiApi::class)
abstract class SkikoRenderingTest {
    companion object {
        init {
            registerSkikoComposeImplementation()
        }
    }
}
