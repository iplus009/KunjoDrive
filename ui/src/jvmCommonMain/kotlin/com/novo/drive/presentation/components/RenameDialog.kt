package com.novo.drive.presentation.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.novo.drive.presentation.components.craft.CraftShapes
import com.novo.drive.presentation.components.craft.CraftSizes
import com.novo.drive.presentation.theme.IplusTheme
import org.jetbrains.compose.resources.stringResource
import com.novo.drive.resources.Res
import com.novo.drive.resources.common_cancel
import com.novo.drive.resources.common_name

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RenameDialog(
    title: String,
    initialValue: String,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var value by rememberSaveable(initialValue) { mutableStateOf(initialValue) }
    val palette = IplusTheme.palette

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = CraftShapes.Sheet,
        containerColor = palette.surfaceColor,
        modifier = Modifier
            .padding(16.dp)
            .border(CraftSizes.Hairline, palette.surfaceBorder, CraftShapes.Sheet),
        title = {
            Text(
                title,
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                label = { Text(stringResource(Res.string.common_name)) }
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(value.trim()) },
                shapes = ButtonDefaults.shapes(),
                enabled = value.isNotBlank() && value.trim() != initialValue
            ) { Text(confirmLabel) }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDismiss,
                shapes = ButtonDefaults.shapes()
            ) { Text(stringResource(Res.string.common_cancel)) }
        }
    )
}
