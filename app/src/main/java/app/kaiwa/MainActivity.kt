package app.kaiwa

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.kaiwa.ui.ChatScreen
import app.kaiwa.ui.EditListScreen
import app.kaiwa.ui.HomeScreen
import app.kaiwa.ui.SettingsScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val store = (application as App).store
        setContent {
            KaiwaTheme {
                val nav = rememberNavController()
                NavHost(nav, startDestination = "home") {
                    composable("home") {
                        HomeScreen(
                            store = store,
                            onFreeTalk = { nav.navigate("chat/free") },
                            onPractice = { id -> nav.navigate("chat/$id") },
                            onEdit = { id -> nav.navigate("edit/$id") },
                            onNewList = { nav.navigate("edit/new") },
                            onSettings = { nav.navigate("settings") },
                        )
                    }
                    composable("chat/{id}") { entry ->
                        val id = entry.arguments?.getString("id")
                        ChatScreen(listId = id.takeUnless { it == "free" }, onBack = { nav.popBackStack() })
                    }
                    composable("edit/{id}") { entry ->
                        val id = entry.arguments?.getString("id")
                        EditListScreen(
                            store = store,
                            listId = id.takeUnless { it == "new" },
                            onDone = { nav.popBackStack() },
                        )
                    }
                    composable("settings") { SettingsScreen(store = store, onBack = { nav.popBackStack() }) }
                }
            }
        }
    }
}

private val Vermilion = Color(0xFFC0392B)

@Composable
fun KaiwaTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = if (dark) darkColorScheme(
        primary = Color(0xFFFF8A75), onPrimary = Color(0xFF3B0A04),
        primaryContainer = Color(0xFF5C1A12), onPrimaryContainer = Color(0xFFFFDAD3),
        secondaryContainer = Color(0xFF2E3440), onSecondaryContainer = Color(0xFFE5E9F0),
    ) else lightColorScheme(
        primary = Vermilion, onPrimary = Color.White,
        primaryContainer = Color(0xFFFFDAD3), onPrimaryContainer = Color(0xFF410000),
        secondaryContainer = Color(0xFFECEFF4), onSecondaryContainer = Color(0xFF1F2430),
        background = Color(0xFFFAF7F2), surface = Color(0xFFFAF7F2),
    )
    MaterialTheme(colorScheme = scheme, content = content)
}
