package com.novo.drive.presentation.components.glass

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.novo.drive.core.security.PinVerificationResult
import com.novo.drive.core.security.VaultSecurityManager
import com.novo.drive.presentation.common.isBengaliUi
import com.novo.drive.presentation.components.craft.CraftPillButton
import com.novo.drive.presentation.components.craft.CraftRadius
import com.novo.drive.presentation.components.craft.CraftShapes
import com.novo.drive.presentation.components.craft.CraftSizes
import com.novo.drive.presentation.components.craft.CraftSpacing
import com.novo.drive.presentation.platform.LocalDeviceOwnerGate
import com.novo.drive.presentation.theme.KunjoTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

enum class VaultDialogMode {
    LOADING,
    SETUP_ENTER_NEW,
    SETUP_CONFIRM,
    OPTIONAL_SECOND_PIN,
    OPTIONAL_SECOND_CONFIRM,
    NORMAL_UNLOCK,
    LOCKED_OUT,
    CHANGE_OLD_PIN,
    CHANGE_NEW_PIN,
    CHANGE_CONFIRM
}

@Composable
fun SecureVaultPinDialog(
    onDismiss: () -> Unit,
    onUnlocked: () -> Unit,
    onDecoyUnlocked: () -> Unit = onDismiss,
    initialMode: VaultDialogMode? = null,
    vaultSecurity: VaultSecurityManager = koinInject()
) {
    val palette = KunjoTheme.palette
    val coroutineScope = rememberCoroutineScope()
    val deviceOwnerGate = LocalDeviceOwnerGate.current
    val isBn = isBengaliUi()

    var mode by remember { mutableStateOf(VaultDialogMode.LOADING) }
    var lockoutSeconds by remember { mutableIntStateOf(0) }

    var enteredPin by remember { mutableStateOf("") }
    var tempPinBuffer by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var successMessage by remember { mutableStateOf<String?>(null) }
    var isVerifying by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val configured = vaultSecurity.isPinConfigured()
        val locked = vaultSecurity.isLockedOut()
        if (locked) {
            mode = VaultDialogMode.LOCKED_OUT
            lockoutSeconds = vaultSecurity.remainingLockoutSeconds()
        } else if (!configured) {
            mode = VaultDialogMode.SETUP_ENTER_NEW
        } else {
            mode = initialMode ?: VaultDialogMode.NORMAL_UNLOCK
        }
    }

    LaunchedEffect(mode, lockoutSeconds) {
        if (mode == VaultDialogMode.LOCKED_OUT) {
            if (lockoutSeconds > 0) {
                delay(1000L)
                lockoutSeconds -= 1
            } else {
                vaultSecurity.resetLockout()
                mode = if (vaultSecurity.isPinConfigured()) {
                    VaultDialogMode.NORMAL_UNLOCK
                } else {
                    VaultDialogMode.SETUP_ENTER_NEW
                }
                errorMessage = null
            }
        }
    }

    val headerTitle = when (mode) {
        VaultDialogMode.LOADING -> if (isBn) "সিকিউরিটি ভল্ট" else "Security Vault"
        VaultDialogMode.SETUP_ENTER_NEW -> if (isBn) "ভল্ট পিন সেট করুন" else "Set Vault PIN"
        VaultDialogMode.SETUP_CONFIRM -> if (isBn) "পিন নিশ্চিত করুন" else "Confirm Vault PIN"
        VaultDialogMode.OPTIONAL_SECOND_PIN -> if (isBn) "২য় পিন (ঐচ্ছিক)" else "2nd PIN (Optional)"
        VaultDialogMode.OPTIONAL_SECOND_CONFIRM -> if (isBn) "২য় পিন নিশ্চিত করুন" else "Confirm 2nd PIN"
        VaultDialogMode.NORMAL_UNLOCK -> if (isBn) "সিকিউরিটি ভল্ট" else "Security Vault"
        VaultDialogMode.LOCKED_OUT -> if (isBn) "ভল্ট লক করা আছে" else "Vault Locked"
        VaultDialogMode.CHANGE_OLD_PIN -> if (isBn) "বর্তমান পিন" else "Current PIN"
        VaultDialogMode.CHANGE_NEW_PIN -> if (isBn) "নতুন ৪-ডিজিট পিন" else "New 4-Digit PIN"
        VaultDialogMode.CHANGE_CONFIRM -> if (isBn) "নতুন পিন নিশ্চিত করুন" else "Confirm New PIN"
    }

    val promptText = when (mode) {
        VaultDialogMode.LOADING -> if (isBn) "ভল্ট প্রস্তুত হচ্ছে..." else "Preparing vault..."
        VaultDialogMode.SETUP_ENTER_NEW -> if (isBn) "প্রথম ৪-ডিজিট পিন সেট করুন" else "Set your primary 4-digit PIN"
        VaultDialogMode.SETUP_CONFIRM -> if (isBn) "একই ৪-ডিজিট পিন পুনরায় দিন" else "Re-enter the same 4-digit PIN"
        VaultDialogMode.OPTIONAL_SECOND_PIN -> if (isBn) "২য় পিন দিতে চাইলে দিন, নতুবা নিচে 'স্কিপ' করুন" else "Set an optional 2nd PIN, or tap Skip below"
        VaultDialogMode.OPTIONAL_SECOND_CONFIRM -> if (isBn) "২য় পিনটি পুনরায় দিয়ে নিশ্চিত করুন" else "Confirm your 2nd PIN"
        VaultDialogMode.NORMAL_UNLOCK -> if (isBn) "আনলক করতে পিন দিন" else "Enter your PIN to unlock"
        VaultDialogMode.LOCKED_OUT -> if (isBn) "অতিরিক্ত ভুল পিন, অনুগ্রহ করে অপেক্ষা করুন" else "Too many wrong attempts, please wait"
        VaultDialogMode.CHANGE_OLD_PIN -> if (isBn) "পিন পরিবর্তনের জন্য বর্তমান পিন দিন" else "Enter current PIN to change"
        VaultDialogMode.CHANGE_NEW_PIN -> if (isBn) "নতুন ৪-ডিজিট পিন দিন" else "Enter new 4-digit PIN"
        VaultDialogMode.CHANGE_CONFIRM -> if (isBn) "নতুন পিনটি পুনরায় দিন" else "Confirm new PIN"
    }

    val panelShape = RoundedCornerShape(CraftRadius.Xxl)
    val keyShape = RoundedCornerShape(CraftRadius.Md)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 400.dp),
            shape = panelShape,
            color = palette.surfaceColor,
            border = BorderStroke(CraftSizes.Hairline, palette.surfaceBorder),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp
        ) {
            Column(
                modifier = Modifier.padding(CraftSpacing.Xl),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = headerTitle,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (isBn) "আপনার ব্যক্তিগত ভল্ট" else "Private encrypted space",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = if (isBn) "বন্ধ করুন" else "Close",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(Modifier.height(CraftSpacing.Md))

                Surface(
                    shape = CraftShapes.Card,
                    color = palette.cardBackground,
                    border = BorderStroke(CraftSizes.Hairline, palette.cardBorder),
                    modifier = Modifier.size(56.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = null,
                            tint = palette.accentPrimary,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }

                Spacer(Modifier.height(CraftSpacing.Md))

                Text(
                    text = promptText,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(Modifier.height(CraftSpacing.Md))

                if (mode == VaultDialogMode.LOCKED_OUT) {
                    Text(
                        text = if (isBn) {
                            "${lockoutSeconds} সেকেন্ড বাকি"
                        } else {
                            "Locked · ${lockoutSeconds}s remaining"
                        },
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.error
                    )
                } else {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(CraftSpacing.Md),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        repeat(4) { index ->
                            val isFilled = index < enteredPin.length
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isFilled) palette.accentPrimary else androidx.compose.ui.graphics.Color.Transparent
                                    )
                                    .border(
                                        width = 1.5.dp,
                                        color = if (isFilled) palette.accentPrimary else MaterialTheme.colorScheme.outline,
                                        shape = CircleShape
                                    )
                            )
                        }
                    }
                }

                errorMessage?.let { error ->
                    Spacer(Modifier.height(CraftSpacing.Sm))
                    Text(
                        text = error,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        textAlign = TextAlign.Center
                    )
                }

                successMessage?.let { success ->
                    Spacer(Modifier.height(CraftSpacing.Sm))
                    Text(
                        text = success,
                        color = palette.accentPrimary,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        textAlign = TextAlign.Center
                    )
                }

                Spacer(Modifier.height(CraftSpacing.Lg))

                val keypadRows = listOf(
                    listOf("1", "2", "3"),
                    listOf("4", "5", "6"),
                    listOf("7", "8", "9"),
                    listOf("BIO", "0", "DEL")
                )

                Column(
                    verticalArrangement = Arrangement.spacedBy(CraftSpacing.Xs),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    keypadRows.forEach { row ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(CraftSpacing.Xs),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            row.forEach { key ->
                                when (key) {
                                    "BIO" -> {
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(52.dp)
                                                .clip(keyShape)
                                                .clickable(
                                                    enabled = mode == VaultDialogMode.NORMAL_UNLOCK && !isVerifying,
                                                    role = Role.Button
                                                ) {
                                                    deviceOwnerGate.require(
                                                        title = "Security Vault",
                                                        subtitle = "Authenticate to unlock",
                                                        onDenied = { errorMessage = it }
                                                    ) {
                                                        coroutineScope.launch {
                                                            vaultSecurity.resetLockout()
                                                            onUnlocked()
                                                        }
                                                    }
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (mode == VaultDialogMode.NORMAL_UNLOCK) {
                                                Icon(
                                                    imageVector = Icons.Filled.Fingerprint,
                                                    contentDescription = "Biometric",
                                                    tint = palette.accentPrimary,
                                                    modifier = Modifier.size(22.dp)
                                                )
                                            }
                                        }
                                    }

                                    "DEL" -> {
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(52.dp)
                                                .clip(keyShape)
                                                .clickable(
                                                    enabled = mode != VaultDialogMode.LOCKED_OUT && enteredPin.isNotEmpty(),
                                                    role = Role.Button
                                                ) {
                                                    if (enteredPin.isNotEmpty()) {
                                                        enteredPin = enteredPin.dropLast(1)
                                                        errorMessage = null
                                                    }
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.Backspace,
                                                contentDescription = "Backspace",
                                                tint = if (enteredPin.isNotEmpty()) {
                                                    MaterialTheme.colorScheme.onSurface
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                                },
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }

                                    else -> {
                                        Surface(
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 52.dp)
                                                .clip(keyShape)
                                                .clickable(
                                                    enabled = mode != VaultDialogMode.LOCKED_OUT && !isVerifying,
                                                    role = Role.Button
                                                ) {
                                                    if (enteredPin.length < 4) {
                                                        val newPin = enteredPin + key
                                                        enteredPin = newPin
                                                        errorMessage = null

                                                        if (newPin.length == 4) {
                                                            isVerifying = true
                                                            coroutineScope.launch {
                                                                try {
                                                                    when (mode) {
                                                                        VaultDialogMode.SETUP_ENTER_NEW -> {
                                                                            tempPinBuffer = newPin
                                                                            enteredPin = ""
                                                                            mode = VaultDialogMode.SETUP_CONFIRM
                                                                        }

                                                                        VaultDialogMode.SETUP_CONFIRM -> {
                                                                            if (newPin == tempPinBuffer) {
                                                                                val ok = vaultSecurity.setupPin(newPin)
                                                                                enteredPin = ""
                                                                                tempPinBuffer = ""
                                                                                if (ok) {
                                                                                    mode = VaultDialogMode.OPTIONAL_SECOND_PIN
                                                                                } else {
                                                                                    errorMessage = if (isBn) {
                                                                                        "১ম পিনটি ২য় পিনের চেয়ে আলাদা হতে হবে!"
                                                                                    } else {
                                                                                        "Primary PIN must differ from 2nd PIN!"
                                                                                    }
                                                                                    mode = VaultDialogMode.SETUP_ENTER_NEW
                                                                                }
                                                                            } else {
                                                                                errorMessage = if (isBn) {
                                                                                    "পিন দুটি মেলেনি! আবার চেষ্টা করুন।"
                                                                                } else {
                                                                                    "PINs do not match! Try again."
                                                                                }
                                                                                enteredPin = ""
                                                                                tempPinBuffer = ""
                                                                                mode = VaultDialogMode.SETUP_ENTER_NEW
                                                                            }
                                                                        }

                                                                        VaultDialogMode.OPTIONAL_SECOND_PIN -> {
                                                                            tempPinBuffer = newPin
                                                                            enteredPin = ""
                                                                            mode = VaultDialogMode.OPTIONAL_SECOND_CONFIRM
                                                                        }

                                                                        VaultDialogMode.OPTIONAL_SECOND_CONFIRM -> {
                                                                            if (newPin == tempPinBuffer) {
                                                                                val ok = vaultSecurity.setupDecoyPin(newPin)
                                                                                if (ok) {
                                                                                    successMessage = if (isBn) {
                                                                                        "পিন সেটআপ সম্পন্ন হয়েছে!"
                                                                                    } else {
                                                                                        "PIN setup complete!"
                                                                                    }
                                                                                    delay(450L)
                                                                                    onUnlocked()
                                                                                } else {
                                                                                    errorMessage = if (isBn) {
                                                                                        "২য় পিনটি ১ম পিনের চেয়ে আলাদা হতে হবে!"
                                                                                    } else {
                                                                                        "2nd PIN must differ from primary PIN!"
                                                                                    }
                                                                                    enteredPin = ""
                                                                                    tempPinBuffer = ""
                                                                                    mode = VaultDialogMode.OPTIONAL_SECOND_PIN
                                                                                }
                                                                            } else {
                                                                                errorMessage = if (isBn) {
                                                                                    "পিন দুটি মেলেনি!"
                                                                                } else {
                                                                                    "PINs do not match!"
                                                                                }
                                                                                enteredPin = ""
                                                                                tempPinBuffer = ""
                                                                                mode = VaultDialogMode.OPTIONAL_SECOND_PIN
                                                                            }
                                                                        }

                                                                        VaultDialogMode.NORMAL_UNLOCK -> {
                                                                            when (val res = vaultSecurity.verifyPin(newPin)) {
                                                                                is PinVerificationResult.Success -> onUnlocked()
                                                                                is PinVerificationResult.DecoySuccess -> onDecoyUnlocked()
                                                                                is PinVerificationResult.Incorrect -> {
                                                                                    enteredPin = ""
                                                                                    errorMessage = if (res.remainingAttempts > 0) {
                                                                                        if (isBn) {
                                                                                            "ভুল পিন! অবশিষ্ট চেষ্টা: ${res.remainingAttempts} বার"
                                                                                        } else {
                                                                                            "Incorrect PIN! Attempts remaining: ${res.remainingAttempts}"
                                                                                        }
                                                                                    } else {
                                                                                        if (isBn) {
                                                                                            "ভুল পিন! ভল্ট সাময়িক লক করা হয়েছে।"
                                                                                        } else {
                                                                                            "Incorrect PIN! Vault temporarily locked."
                                                                                        }
                                                                                    }
                                                                                }

                                                                                is PinVerificationResult.LockedOut -> {
                                                                                    enteredPin = ""
                                                                                    mode = VaultDialogMode.LOCKED_OUT
                                                                                    lockoutSeconds = res.remainingSeconds
                                                                                }
                                                                            }
                                                                        }

                                                                        VaultDialogMode.CHANGE_OLD_PIN -> {
                                                                            when (val res = vaultSecurity.verifyPin(newPin)) {
                                                                                is PinVerificationResult.Success -> {
                                                                                    enteredPin = ""
                                                                                    mode = VaultDialogMode.CHANGE_NEW_PIN
                                                                                }

                                                                                is PinVerificationResult.LockedOut -> {
                                                                                    enteredPin = ""
                                                                                    mode = VaultDialogMode.LOCKED_OUT
                                                                                    lockoutSeconds = res.remainingSeconds
                                                                                }

                                                                                else -> {
                                                                                    enteredPin = ""
                                                                                    errorMessage = if (isBn) {
                                                                                        "বর্তমান পিনটি সঠিক নয়!"
                                                                                    } else {
                                                                                        "Current PIN is incorrect!"
                                                                                    }
                                                                                }
                                                                            }
                                                                        }

                                                                        VaultDialogMode.CHANGE_NEW_PIN -> {
                                                                            tempPinBuffer = newPin
                                                                            enteredPin = ""
                                                                            mode = VaultDialogMode.CHANGE_CONFIRM
                                                                        }

                                                                        VaultDialogMode.CHANGE_CONFIRM -> {
                                                                            if (newPin == tempPinBuffer) {
                                                                                val ok = vaultSecurity.setupPin(newPin)
                                                                                enteredPin = ""
                                                                                tempPinBuffer = ""
                                                                                if (ok) {
                                                                                    mode = VaultDialogMode.OPTIONAL_SECOND_PIN
                                                                                } else {
                                                                                    errorMessage = if (isBn) {
                                                                                        "নতুন পিনটি ২য় পিনের চেয়ে আলাদা হতে হবে!"
                                                                                    } else {
                                                                                        "New PIN must differ from 2nd PIN!"
                                                                                    }
                                                                                    mode = VaultDialogMode.CHANGE_NEW_PIN
                                                                                }
                                                                            } else {
                                                                                errorMessage = if (isBn) {
                                                                                    "নতুন পিন দুটি মেলেনি!"
                                                                                } else {
                                                                                    "New PINs do not match!"
                                                                                }
                                                                                enteredPin = ""
                                                                                tempPinBuffer = ""
                                                                                mode = VaultDialogMode.CHANGE_NEW_PIN
                                                                            }
                                                                        }

                                                                        else -> Unit
                                                                    }
                                                                } finally {
                                                                    isVerifying = false
                                                                }
                                                            }
                                                        }
                                                    }
                                                },
                                            shape = keyShape,
                                            color = palette.cardBackground,
                                            border = BorderStroke(CraftSizes.Hairline, palette.cardBorder),
                                            tonalElevation = 0.dp,
                                            shadowElevation = 0.dp
                                        ) {
                                            Box(
                                                modifier = Modifier.height(52.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = key,
                                                    style = MaterialTheme.typography.titleLarge.copy(
                                                        fontWeight = FontWeight.Medium
                                                    ),
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(CraftSpacing.Md))

                if (mode == VaultDialogMode.OPTIONAL_SECOND_PIN || mode == VaultDialogMode.OPTIONAL_SECOND_CONFIRM) {
                    CraftPillButton(
                        label = if (isBn) "স্কিপ করুন (২য় পিন লাগবে না)" else "Skip (No 2nd PIN)",
                        onClick = onUnlocked,
                        selected = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else if (mode == VaultDialogMode.NORMAL_UNLOCK) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = {
                                deviceOwnerGate.require(
                                    title = "Security Vault",
                                    subtitle = if (isBn) {
                                        "বায়োমেট্রিক বা স্ক্রিন লক দিয়ে ভল্ট রিসেট করুন"
                                    } else {
                                        "Verify biometrics or screen lock to reset vault"
                                    },
                                    onDenied = { errorMessage = it }
                                ) {
                                    coroutineScope.launch {
                                        vaultSecurity.resetLockout()
                                        enteredPin = ""
                                        tempPinBuffer = ""
                                        mode = VaultDialogMode.SETUP_ENTER_NEW
                                    }
                                }
                            }
                        ) {
                            Text(
                                text = if (isBn) "পিন ভুলে গেছেন?" else "Forgot PIN?",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(
                            onClick = {
                                enteredPin = ""
                                errorMessage = null
                                mode = VaultDialogMode.CHANGE_OLD_PIN
                            }
                        ) {
                            Text(
                                text = if (isBn) "পিন পরিবর্তন" else "Change PIN",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.accentPrimary
                            )
                        }
                    }
                }
            }
        }
    }
}
