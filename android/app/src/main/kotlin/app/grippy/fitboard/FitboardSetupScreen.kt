// SPDX-License-Identifier: MPL-2.0
// Grippy: Settings → TV dashboard — paste the Fitboard link once. Not part of upstream.

package app.grippy.fitboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.grippy.measure.OutlinedCard
import app.grippy.measure.PrimaryButton
import app.grippy.measure.measureColors
import app.grippy.measure.textStyle
import java.text.DateFormat
import java.util.Date

@Composable
fun FitboardSetupScreen(modifier: Modifier = Modifier) {
    val c = measureColors()
    val context = LocalContext.current
    var link by remember { mutableStateOf(Fitboard.link(context)) }
    var text by remember { mutableStateOf("") }
    val status by Fitboard.status.collectAsState()
    val parsed = Fitboard.parse(text)

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            "Your Fitboard shows your training on a TV: the muscles you worked, your pull-ups and push-ups, " +
                "and your latest sets. Grippy sends what you measure there by itself.",
            style = textStyle(14.sp, FontWeight.Normal, c.text2),
        )
        if (link != null) {
            OutlinedCard {
                Column(Modifier.padding(14.dp)) {
                    Text("Connected", style = textStyle(16.sp, FontWeight.SemiBold, c.text))
                    Text(link!!.url, style = textStyle(13.sp, FontWeight.Normal, c.text2))
                    Spacer(Modifier.height(6.dp))
                    val line = when {
                        status.error != null -> "Not sent: ${status.error}. Trying again in a minute."
                        status.sentAt > 0 -> "Sent ${status.sets} sets at ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(status.sentAt))}."
                        else -> "Sends after your next measurement, or in a few seconds."
                    }
                    Text(line, style = textStyle(13.sp, FontWeight.Normal, if (status.error != null) c.right else c.text3))
                    TextButton(onClick = { Fitboard.connect(context, null); link = null }) {
                        Text("Disconnect", style = textStyle(14.sp, FontWeight.Medium, c.text2))
                    }
                }
            }
        } else {
            OutlinedTextField(
                value = text, onValueChange = { text = it }, singleLine = true,
                label = { Text("Phone link from your Fitboard") }, modifier = Modifier.fillMaxWidth(),
                isError = text.isNotBlank() && parsed == null,
            )
            Text(
                "It looks like https://…/#w=… and includes the key that lets Grippy add sets. Keep it to yourself.",
                style = textStyle(12.5.sp, FontWeight.Normal, c.text3),
            )
            PrimaryButton("Connect", enabled = parsed != null, onClick = {
                Fitboard.connect(context, parsed)
                link = parsed
                text = ""
            })
        }
    }
}
