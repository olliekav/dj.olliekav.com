package com.olliekav.oksessions

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import com.olliekav.oksessions.core.Mix
import com.olliekav.oksessions.core.MixApi
import com.olliekav.oksessions.core.Order
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

class OKSessionsApp : Application() {
    override fun onCreate() {
        super.onCreate()
        com.olliekav.oksessions.ui.ArtworkRenderer.init(assets)
    }

    val http = OkHttpClient()
    val api by lazy { MixApi(BuildConfig.API_BASE_URL.toHttpUrl(), http) }
    val library by lazy { MixLibrary(api, getSharedPreferences("library", Context.MODE_PRIVATE)) }
    val newMixAlerts by lazy { NewMixAlerts(this, api) }
}

/** The list of mixes, shared by the UI and the playback service (Android Auto browses it too). */
class MixLibrary(private val api: MixApi, private val prefs: SharedPreferences? = null) {
    sealed interface State {
        data object Idle : State
        data object Loading : State
        data object Loaded : State
        data class Failed(val message: String) : State
    }

    private val _mixes = MutableStateFlow<List<Mix>>(emptyList())
    val mixes: StateFlow<List<Mix>> = _mixes.asStateFlow()
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    /** Latest or oldest first, for the app, the queue and Android Auto; kept between launches. */
    private val _order = MutableStateFlow(
        prefs?.getString(ORDER_KEY, null)?.let { saved -> Order.entries.firstOrNull { it.name == saved } } ?: Order.Newest,
    )
    val order: StateFlow<Order> = _order.asStateFlow()

    fun setOrder(order: Order) {
        _order.value = order
        prefs?.edit()?.putString(ORDER_KEY, order.name)?.apply()
    }

    /** The mixes in the chosen order. */
    val sortedMixes: List<Mix> get() = com.olliekav.oksessions.core.sorted(_mixes.value, _order.value)

    /** Loads the mixes; on failure keeps any already loaded. */
    suspend fun refresh() {
        if (_mixes.value.isEmpty()) _state.value = State.Loading
        try {
            _mixes.value = api.mixes()
            _state.value = State.Loaded
        } catch (e: Exception) {
            _state.value = State.Failed(e.message ?: "Couldn't load the mixes.")
        }
    }

    /** Loads once if nothing's loaded yet (for the playback service and Android Auto); in the chosen order. */
    suspend fun ensureLoaded(): List<Mix> {
        if (_mixes.value.isEmpty()) refresh()
        return sortedMixes
    }

    /** Back to nothing loaded, as on a fresh launch. */
    @VisibleForTesting internal fun reset() {
        _mixes.value = emptyList()
        _state.value = State.Idle
    }

    fun mix(number: Int): Mix? = _mixes.value.firstOrNull { it.number == number }

    private companion object {
        const val ORDER_KEY = "order"
    }
}
