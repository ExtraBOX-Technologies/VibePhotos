package tech.extrabox.vibephotos

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.gif.AnimatedImageDecoder
import coil3.memory.MemoryCache
import coil3.request.crossfade
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tech.extrabox.vibephotos.data.LibraryRepository
import tech.extrabox.vibephotos.data.SettingsStore
import tech.extrabox.vibephotos.data.Store
import tech.extrabox.vibephotos.data.ThumbnailFetcher
import tech.extrabox.vibephotos.data.ThumbnailKeyer
import tech.extrabox.vibephotos.localsend.ReceiveState
import tech.extrabox.vibephotos.nearby.Nearby
import tech.extrabox.vibephotos.nearby.NearbyService
import tech.extrabox.vibephotos.nearby.Notices

val Context.app: App get() = applicationContext as App

class App : Application(), SingletonImageLoader.Factory {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settings by lazy { SettingsStore(this) }
    val store by lazy { Store(this, scope) }
    val library by lazy { LibraryRepository(this, scope) }
    val nearby by lazy { Nearby(this, scope, store, settings) }
    val notices by lazy { Notices(this) }

    private val visibleScreens = MutableStateFlow(0)

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) = visibleScreens.update { it + 1 }

            override fun onActivityStopped(activity: Activity) = visibleScreens.update { it - 1 }

            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit

            override fun onActivityResumed(activity: Activity) = Unit

            override fun onActivityPaused(activity: Activity) = Unit

            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit

            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        scope.launch {
            visibleScreens.collect { if (it > 0) nearby.hold(SCREEN) else nearby.release(SCREEN) }
        }
        NearbyService.keepInStep(this, scope)
        // On screen, a sheet asks. Otherwise a notification does.
        scope.launch {
            combine(nearby.receiving, visibleScreens) { state, visible -> state to (visible > 0) }
                .collect { (state, visible) -> notify(state, visible) }
        }
    }

    private fun notify(state: ReceiveState, visible: Boolean) {
        if (visible || state !is ReceiveState.Asking) notices.withdrawOffer()
        if (visible) return
        when (state) {
            is ReceiveState.Asking -> notices.offer(state.offer)
            is ReceiveState.Finished -> {
                notices.finished(state)
                nearby.dismissReceived(state.offer)
            }
            is ReceiveState.Message -> notices.message(state.offer.sender.alias, state.text)
            else -> Unit
        }
    }

    override fun newImageLoader(context: Context): ImageLoader {
        return ImageLoader.Builder(context)
            .components {
                add(ThumbnailKeyer())
                add(ThumbnailFetcher.Factory())
                add(AnimatedImageDecoder.Factory())
            }
            .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.25).build() }
            // Everything is already on the phone.
            .diskCache(null)
            .crossfade(120)
            .build()
    }

    private companion object {
        const val SCREEN = "screen"
    }
}
