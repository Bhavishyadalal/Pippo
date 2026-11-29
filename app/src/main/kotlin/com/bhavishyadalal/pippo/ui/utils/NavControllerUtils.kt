// NavControllerUtils.kt

package com.bhavishyadalal.pippo.ui.utils

import androidx.navigation.NavController
import com.bhavishyadalal.pippo.ui.screens.Screens

fun NavController.backToMain() {
    val mainRoutes = Screens.MainScreens.map { it.route }

    while (previousBackStackEntry != null &&
        currentBackStackEntry?.destination?.route !in mainRoutes
    ) {
        popBackStack()
    }
}
