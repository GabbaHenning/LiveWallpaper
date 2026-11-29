package app.rekorder.ui

import androidx.compose.runtime.Composable
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument

@Composable
fun RekorderNavHost() {
    val nav = rememberNavController()
    NavHost(navController = nav, startDestination = "home") {
        composable("home") {
            HomeScreen(
                onRecord = { nav.navigate("record") },
                onSettings = { nav.navigate("settings") },
                onEdit = { name -> nav.navigate("edit/$name") },
                onConference = { nav.navigate("conference") },
            )
        }
        composable("conference") {
            ConferenceHubScreen(
                onBack = { nav.popBackStack() },
                onEnterRoom = { nav.navigate("conference/room") },
                onScanQr = { nav.navigate("conference/scan") },
            )
        }
        composable("conference/scan") {
            QrScanScreen(
                onBack = { nav.popBackStack() },
                onScanned = { text ->
                    nav.popBackStack()
                    try {
                        app.rekorder.conference.ConferenceController.join(text)
                        nav.navigate("conference/room")
                    } catch (e: Exception) {
                        app.rekorder.conference.ConferenceController.notify(
                            "Beitritt fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}"
                        )
                    }
                },
            )
        }
        composable("conference/room") {
            ConferenceRoomScreen(
                onBack = { nav.popBackStack() },
                onOpenRecording = { name -> nav.navigate("edit/$name") { popUpTo("home") } },
            )
        }
        composable("record") {
            RecordScreen(
                onFinished = { name ->
                    nav.navigate("edit/$name") { popUpTo("home") }
                },
            )
        }
        composable("settings") {
            SettingsScreen(onBack = { nav.popBackStack() })
        }
        composable(
            "edit/{file}",
            arguments = listOf(navArgument("file") { type = NavType.StringType }),
        ) { entry ->
            EditorScreen(
                fileName = entry.arguments?.getString("file").orEmpty(),
                onBack = { nav.popBackStack() },
            )
        }
    }
}
