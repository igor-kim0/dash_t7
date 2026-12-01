package com.dash.headunit.widgets

import android.content.Context
import android.widget.FrameLayout
import com.dash.headunit.dashboard.WidgetSettingsStore
import com.dash.headunit.music.MusicHub
import com.dash.headunit.radio.RadioHub
import com.dash.headunit.music.SpectrumHub
import com.dash.headunit.music.YandexMusicHub
import com.dash.headunit.theme.DashTheme

/**
 * Виджет «Спектр»: только блок спектра ([SpectrumView]) на весь виджет.
 * Вид — опция виджета ([SpectrumView.OPT_SPECTRUM_STYLE]). Полосы — из
 * [SpectrumHub]: реальный звук (Visualizer) или имитация, пока играет
 * плеер ([MusicHub]), Яндекс Музыка или штатное радио.
 */
class SpectrumWidgetView(
    context: Context,
    theme: DashTheme,
    private val widgetId: String,
    settingsStore: WidgetSettingsStore
) : FrameLayout(context) {

    private val key = "spectrum:$widgetId"
    private val playingListener: () -> Unit = { updatePlaying() }

    init {
        addView(
            SpectrumView(context, theme, SpectrumView.style(settingsStore, widgetId)),
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        MusicHub.init(context)
        MusicHub.addListener(playingListener)
        MusicHub.ensurePolling()
        YandexMusicHub.init(context)
        YandexMusicHub.addListener(playingListener)
        YandexMusicHub.ensurePolling()
        RadioHub.init(context)
        RadioHub.addListener(playingListener)
        updatePlaying()
    }

    override fun onDetachedFromWindow() {
        SpectrumHub.clearPlaying(key)
        RadioHub.removeListener(playingListener)
        YandexMusicHub.removeListener(playingListener)
        MusicHub.removeListener(playingListener)
        super.onDetachedFromWindow()
    }

    /** Для имитации спектра: играет ли хоть что-то. */
    private fun updatePlaying() {
        val playing = MusicHub.data?.playing == true ||
            YandexMusicHub.data?.playing == true ||
            RadioHub.state.playing == true
        SpectrumHub.setPlaying(key, playing)
    }
}
