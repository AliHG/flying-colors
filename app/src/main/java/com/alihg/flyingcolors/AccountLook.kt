package com.alihg.flyingcolors

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MonetizationOn
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Savings
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Work
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.alihg.flyingcolors.data.DEFAULT_COLOR_KEY
import com.alihg.flyingcolors.data.DEFAULT_ICON_KEY

/** Account icons by stored name (standard Material icons). The order is the order they're offered in. */
val ACCOUNT_ICONS: Map<String, ImageVector> by lazy {
    linkedMapOf(
        DEFAULT_ICON_KEY to Icons.Filled.CreditCard,
        "wallet" to Icons.Filled.AccountBalanceWallet,
        "cash" to Icons.Filled.Payments,
        "coin" to Icons.Filled.MonetizationOn,
        "bank" to Icons.Filled.AccountBalance,
        "savings" to Icons.Filled.Savings,
        "work" to Icons.Filled.Work,
        "person" to Icons.Filled.Person,
        "safe" to Icons.Filled.Lock,
        "home" to Icons.Filled.Home,
        "phone" to Icons.Filled.Smartphone,
        "land" to Icons.Filled.Landscape,
    )
}

/** Colours by stored name, each dark enough for a white icon in either theme. */
val ACCOUNT_COLORS: Map<String, Color> = linkedMapOf(
    DEFAULT_COLOR_KEY to Color(0xFF2F5DA8),
    "teal" to Color(0xFF00796B),
    "green" to Color(0xFF2E7D32),
    "red" to Color(0xFFB83B2E),
    "amber" to Color(0xFF9A6700),
    "purple" to Color(0xFF6A45B0),
    "pink" to Color(0xFFA9306B),
    "grey" to Color(0xFF546E7A),
)

/** An account's icon on its colour. A name this version doesn't know shows the default. */
@Composable
fun AccountBadge(iconKey: String, colorKey: String, modifier: Modifier = Modifier, size: Dp = 36.dp) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .background(ACCOUNT_COLORS[colorKey] ?: ACCOUNT_COLORS.getValue(DEFAULT_COLOR_KEY), CircleShape),
    ) {
        Icon(
            ACCOUNT_ICONS[iconKey] ?: ACCOUNT_ICONS.getValue(DEFAULT_ICON_KEY),
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(size * 0.58f),
        )
    }
}
