package com.chandan.pulsetube.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.chandan.pulsetube.R
import com.chandan.pulsetube.ui.components.GlassButton
import kotlinx.coroutines.delay

@Composable
internal fun SupportPaymentDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var offerPaymentApp by remember { mutableStateOf(false) }
    var paymentAppUnavailable by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(5_000L)
        offerPaymentApp = true
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
            val qrSize = minOf(maxWidth - 24.dp, maxHeight - 154.dp, 420.dp).coerceAtLeast(96.dp)
            Surface(
                modifier = Modifier.widthIn(max = 456.dp).fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()).padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Support PulseTube", style = MaterialTheme.typography.titleLarge)
                    Image(
                        painter = painterResource(R.drawable.support_pulsetube_qr),
                        contentDescription = "Support PulseTube UPI QR code",
                        modifier = Modifier.size(qrSize).clip(RoundedCornerShape(12.dp))
                    )
                    Text(
                        if (paymentAppUnavailable) "No UPI app is available. You can scan the QR code from another device."
                        else "Scan the QR code with your payment app.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (offerPaymentApp && !paymentAppUnavailable) {
                        GlassButton(onClick = {
                            val payment = Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse(context.getString(R.string.support_payment_uri))
                            )
                            if (payment.resolveActivity(context.packageManager) == null) {
                                paymentAppUnavailable = true
                            } else {
                                try {
                                    context.startActivity(Intent.createChooser(payment, "Open in a UPI app"))
                                } catch (_: ActivityNotFoundException) {
                                    paymentAppUnavailable = true
                                }
                            }
                        }) {
                            Text("Open payment app")
                        }
                    }
                    TextButton(onClick = onDismiss) { Text("Done") }
                }
            }
        }
    }
}
