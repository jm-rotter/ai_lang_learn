package app.kaiwa

import android.app.Application
import app.kaiwa.data.Store

class App : Application() {
    val store by lazy { Store(this) }
}
