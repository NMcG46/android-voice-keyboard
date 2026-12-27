// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.screens

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import helium314.keyboard.settings.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import helium314.keyboard.latin.details.Detail
import helium314.keyboard.latin.details.MyDetails
import helium314.keyboard.settings.SearchScreen
import helium314.keyboard.settings.dialogs.ConfirmationDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The email addresses, phone numbers and such the keyboard remembers: view, search and delete them. */
@Composable
fun MyDetailsScreen(onClickBack: () -> Unit) {
    val ctx = LocalContext.current
    var details: List<Detail>? by remember { mutableStateOf(null) }
    var showClearDialog by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        // again on every return to the screen: they are used while typing in other apps
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            details = withContext(Dispatchers.IO) { LatinIME.getInstance()?.myDetails?.known?.ifEmpty { null } ?: MyDetails.read(ctx) }
        }
    }
    val list = details
    SearchScreen(
        onClickBack = onClickBack,
        title = { Text(if (list == null) stringResource(R.string.my_details) else "${stringResource(R.string.my_details)} (${list.size})") },
        filteredItems = { term -> list.orEmpty().filter { it.text.contains(term, ignoreCase = true) } },
        menu = listOf(stringResource(R.string.clear_all) to { showClearDialog = true }),
        content = if (list != null && list.isEmpty()) { {
            Text(
                stringResource(R.string.my_details_empty),
                modifier = Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } } else null,
        itemContent = { item ->
            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 16.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(item.text, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(R.string.my_details_uses, stringResource(item.kind.label), item.uses),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = {
                        MyDetails.remove(ctx, LatinIME.getInstance()?.myDetails, item.text)
                        details = details?.minus(item)
                    }) {
                        Icon(painterResource(R.drawable.ic_bin), stringResource(R.string.delete))
                    }
                }
            }
        }
    )
    if (showClearDialog) {
        ConfirmationDialog(
            onDismissRequest = { showClearDialog = false },
            onConfirmed = {
                showClearDialog = false
                MyDetails.deleteAll(ctx, LatinIME.getInstance()?.myDetails)
                details = emptyList()
            },
            title = { Text(stringResource(R.string.my_details_clear)) },
            content = { Text(stringResource(R.string.my_details_clear_text)) },
            confirmButtonText = stringResource(R.string.clear_all),
            cancelButtonText = stringResource(android.R.string.cancel),
        )
    }
}

private val Detail.Kind.label get() = when (this) {
    Detail.Kind.EMAIL -> R.string.my_details_email
    Detail.Kind.USERNAME -> R.string.my_details_username
    Detail.Kind.PHONE -> R.string.my_details_phone
    Detail.Kind.ADDRESS -> R.string.my_details_address
}
