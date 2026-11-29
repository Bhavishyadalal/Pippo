package com.bhavishyadalal.pippo.ui.screens.setup.welcome

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.bhavishyadalal.pippo.ui.brand.PippoCharacter
import com.bhavishyadalal.pippo.ui.brand.PippoPose

@Composable
internal fun WelcomeGirl(modifier: Modifier = Modifier) {
    PippoCharacter(PippoPose.Welcome, modifier)
}
