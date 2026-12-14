package com.novo.drive.presentation.components.craft

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

/** Strict 4dp spacing scale matching the Kunjo Drive Craft design system. */
object CraftSpacing {
    val Xxs = 4.dp
    val Xs = 8.dp
    val Sm = 12.dp
    val Md = 16.dp
    val Lg = 20.dp
    val Xl = 24.dp
    val Xxl = 32.dp

    val PageMobile = 20.dp
    val PageDesktop = 28.dp
    val CardPadding = 16.dp
    val CardPaddingLarge = 20.dp
    val SectionGap = 24.dp
    val GroupGap = 8.dp
    val ItemGap = 12.dp
}

/** Tactile rounded corners replacing jagged cut-corners. */
object CraftRadius {
    val Sm = 8.dp
    val Md = 12.dp
    val Lg = 16.dp
    val Xl = 20.dp
    val Xxl = 24.dp
    val Pill = 999.dp
}

/** Reusable component shapes mapped to the Craft radius scale. */
object CraftShapes {
    val Card = RoundedCornerShape(CraftRadius.Lg)
    val CardCompact = RoundedCornerShape(CraftRadius.Md)
    val Input = RoundedCornerShape(CraftRadius.Md)
    val Pill = RoundedCornerShape(CraftRadius.Pill)
    val Sheet = RoundedCornerShape(topStart = CraftRadius.Xxl, topEnd = CraftRadius.Xxl)
}

/** Standard component dimensions and hairline stroke constants. */
object CraftSizes {
    val Hairline = 1.dp
    val MinTouchTarget = 48.dp
    val IconSm = 18.dp
    val IconMd = 20.dp
    val IconLg = 24.dp
    val SidebarWidth = 232.dp
    val SearchBarHeight = 48.dp
    val PillBarHeight = 60.dp
}
