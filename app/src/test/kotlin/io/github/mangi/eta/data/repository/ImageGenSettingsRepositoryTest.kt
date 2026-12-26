package io.github.mangi.eta.data.repository

import android.app.Application
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.model.ImageGenAspectRatio
import io.github.mangi.eta.data.model.ImageGenBackend
import io.github.mangi.eta.data.model.ImageGenSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class ImageGenSettingsRepositoryTest {

    /**
     * 回归：启用开关打开后退出重进仍关闭。开关走 setEnabled 即时落盘，
     * 重新读取（模拟重进页面）必须仍为开启，且不覆盖其它已存配置。
     */
    @Test
    fun setEnabledPersistsAcrossRereadAndPreservesOtherSettings() = runBlocking {
        SettingsDataStore.init(RuntimeEnvironment.getApplication())
        val baseline = ImageGenSettings(
            enabled = false,
            backend = ImageGenBackend.DOUBAO,
            defaultAspectRatio = ImageGenAspectRatio.RATIO_16_9,
        )
        ImageGenSettingsRepository.save(baseline)
        assertFalse(ImageGenSettingsRepository.settings().enabled)

        ImageGenSettingsRepository.setEnabled(true)

        val reread = ImageGenSettingsRepository.settings()
        assertTrue(reread.enabled)
        assertEquals(baseline.copy(enabled = true), reread)

        ImageGenSettingsRepository.setEnabled(false)
        assertEquals(baseline, ImageGenSettingsRepository.settings())
    }

    /** 从未保存过配置时直接拨开关，也要落盘而不是被默认值吞掉。 */
    @Test
    fun setEnabledFromDefaultsPersists() = runBlocking {
        SettingsDataStore.init(RuntimeEnvironment.getApplication())
        ImageGenSettingsRepository.save(ImageGenSettings())

        ImageGenSettingsRepository.setEnabled(true)

        assertTrue(ImageGenSettingsRepository.settings().enabled)
    }
}
