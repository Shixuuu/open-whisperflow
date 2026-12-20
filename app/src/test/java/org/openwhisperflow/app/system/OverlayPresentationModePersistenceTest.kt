package org.openwhisperflow.app.system

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.openwhisperflow.app.AppContainer
import org.openwhisperflow.app.core.OverlayPresentationMode
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OverlayPresentationModePersistenceTest {

    @Test
    fun defaultsToFullScreenAndPersistsDynamicIslandSelection() {
        val context: Context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("open_whisperflow_prefs", Context.MODE_PRIVATE).edit().clear().commit()

        val firstContainer = AppContainer(context)
        assertEquals(OverlayPresentationMode.FULL_SCREEN, firstContainer.overlayPresentationMode.value)

        firstContainer.setOverlayPresentationMode(OverlayPresentationMode.DYNAMIC_ISLAND)
        assertEquals(OverlayPresentationMode.DYNAMIC_ISLAND, firstContainer.overlayPresentationMode.value)

        val secondContainer = AppContainer(context)
        assertEquals(OverlayPresentationMode.DYNAMIC_ISLAND, secondContainer.overlayPresentationMode.value)

        secondContainer.setOverlayPresentationMode(OverlayPresentationMode.FULL_SCREEN)
        assertEquals(OverlayPresentationMode.FULL_SCREEN, AppContainer(context).overlayPresentationMode.value)
    }
}
