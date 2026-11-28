package org.prashisalive.smartremote.app

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.MainScope
import org.prashisalive.smartremote.support.AppSettings
import org.prashisalive.smartremote.support.KeystorePairingStore

/** The app's single object graph (no DI framework): settings, pairing store and the [RemoteModel]. */
class SmartRemoteApp : Application() {
    lateinit var model: RemoteModel
        private set

    override fun onCreate() {
        super.onCreate()
        model = RemoteModel(this, AppSettings(this), KeystorePairingStore(this), MainScope())
        // Connect only while the app is visible (plan section 4); close the sockets cleanly when it isn't.
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = model.onForeground()
            override fun onStop(owner: LifecycleOwner) = model.onBackground()
        })
        model.start()
    }
}
