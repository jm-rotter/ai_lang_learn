package app.kaiwa

import android.app.Application
import app.kaiwa.ai.LocalLlm
import app.kaiwa.data.Store

class App : Application() {
    val store by lazy { Store(this) }
    /** The on-device model engine, shared by all chats (loading it is slow). */
    val llm by lazy { LocalLlm(this) }
}
