package com.example.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.CountryOption
import com.example.model.LogLine
import com.example.model.VaultAccount
import com.example.storage.TotpCodeGenerator
import com.example.ui.theme.DeepSpaceBg
import com.example.ui.theme.DeepSpaceCard
import com.example.ui.theme.GlassBorder
import com.example.ui.theme.JetBrainsMonoFont
import com.example.ui.theme.LocalPerformanceProfile
import com.example.ui.theme.NeonCyan
import com.example.ui.theme.NeonGreen
import com.example.ui.theme.NeonOrange
import com.example.ui.theme.NeonPurple
import com.example.ui.theme.NeonRed
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.appleGlassSurface
import com.example.ui.theme.pressableScale
import kotlinx.coroutines.delay

@Composable
fun VaultLogsScreen(
  accounts: List<VaultAccount>,
  logs: List<LogLine>,
  onExportXlsx: () -> Unit,
  onShareXlsx: () -> Unit,
  onClearVault: () -> Unit,
  onBackToBrowser: () -> Unit,
  modifier: Modifier = Modifier,
) {
  BackHandler { onBackToBrowser() }

  val profile = LocalPerformanceProfile.current
  val context = LocalContext.current
  var showVaultTab by remember { mutableStateOf(true) }
  var logFilterSlot by remember { mutableIntStateOf(-1) }
  var confirmClearDialog by remember { mutableStateOf(false) }
  var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

  // Tick TOTP countdown only when Vault tab is visible and has saved accounts
  LaunchedEffect(showVaultTab, accounts.isNotEmpty()) {
    if (!showVaultTab || accounts.isEmpty()) return@LaunchedEffect
    while (true) {
      delay(1000L)
      nowMs = System.currentTimeMillis()
    }
  }

  val reversedAccounts = remember(accounts) { accounts.asReversed() }

  Box(
    modifier = modifier.fillMaxSize().background(DeepSpaceBg),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier =
        Modifier
          .widthIn(max = 840.dp)
          .fillMaxSize()
          .padding(horizontal = 12.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      // Apple-style Glass Segmented Switch: Vault vs Live Logs
      Row(
        modifier =
          Modifier
            .fillMaxWidth()
            .appleGlassSurface(
              shape = RoundedCornerShape(14.dp),
              tier = profile.tier,
              tintColor = DeepSpaceCard,
              borderColor = GlassBorder,
            )
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        SubSegmentButton(
          label = "Saved Vault (${accounts.size})",
          selected = showVaultTab,
          onClick = { showVaultTab = true },
          modifier = Modifier.weight(1f).testTag("segment_vault"),
        )
        SubSegmentButton(
          label = "Live Logs (${logs.size})",
          selected = !showVaultTab,
          onClick = { showVaultTab = false },
          modifier = Modifier.weight(1f).testTag("segment_logs"),
        )
      }

      if (showVaultTab) {
        // Export + Share + Clear Toolbar
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Button(
            onClick = onExportXlsx,
            enabled = accounts.isNotEmpty(),
            colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent),
            contentPadding = PaddingValues(0.dp),
            shape = RoundedCornerShape(12.dp),
            modifier =
              Modifier
                .weight(1f)
                .height(48.dp)
                .background(
                  brush =
                    if (accounts.isNotEmpty()) {
                      Brush.horizontalGradient(listOf(NeonPurple, NeonOrange))
                    } else {
                      Brush.horizontalGradient(listOf(DeepSpaceCard, DeepSpaceCard))
                    },
                  shape = RoundedCornerShape(12.dp),
                )
                .testTag("download_xlsx_button"),
          ) {
            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(
              text = stringResource(R.string.download_xlsx_btn),
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
            )
          }

          OutlinedButton(
            onClick = onShareXlsx,
            enabled = accounts.isNotEmpty(),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.height(48.dp).testTag("share_xlsx_button"),
          ) {
            Icon(Icons.Default.Share, contentDescription = "Share Excel", modifier = Modifier.size(18.dp))
          }

          OutlinedButton(
            onClick = { confirmClearDialog = true },
            enabled = accounts.isNotEmpty(),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.height(48.dp).testTag("clear_vault_button"),
          ) {
            Icon(
              Icons.Default.DeleteOutline,
              contentDescription = stringResource(R.string.clear_vault_btn),
              tint = if (accounts.isNotEmpty()) NeonRed else TextMuted,
              modifier = Modifier.size(18.dp),
            )
          }
        }

        if (accounts.isEmpty()) {
          Box(
            modifier =
              Modifier
                .fillMaxSize()
                .appleGlassSurface(
                  shape = RoundedCornerShape(18.dp),
                  tier = profile.tier,
                  tintColor = DeepSpaceCard,
                  borderColor = GlassBorder,
                )
                .padding(24.dp),
            contentAlignment = Alignment.Center,
          ) {
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                text = stringResource(R.string.vault_empty_title),
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary,
              )
              Text(
                text = stringResource(R.string.vault_empty_desc),
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
              )
            }
          }
        } else {
          val timeStep = nowMs / 30_000L
          val secsLeft = TotpCodeGenerator.secondsRemaining(nowMs)

          LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("vault_accounts_list"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            items(reversedAccounts, key = { "${it.phone}_${it.twoFaKey}_${it.createdAt}" }) { acc ->
              VaultAccountCard(
                account = acc,
                timeStep = timeStep,
                secsLeft = secsLeft,
                onCopy = { label, value ->
                  if (value.isNotBlank()) {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText(label, value))
                    Toast.makeText(context, "$label copied", Toast.LENGTH_SHORT).show()
                  }
                },
              )
            }
          }
        }
      } else {
        // Live Logs Filter Row
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          val filters = listOf(-1 to "All", 0 to "T1", 1 to "T2", 2 to "T3", 3 to "T4")
          filters.forEach { (slot, label) ->
            val active = logFilterSlot == slot
            Box(
              modifier =
                Modifier
                  .weight(1f)
                  .heightIn(min = 38.dp)
                  .clip(RoundedCornerShape(10.dp))
                  .background(
                    if (active) NeonPurple.copy(alpha = 0.25f) else DeepSpaceCard
                  )
                  .border(
                    width = 1.dp,
                    color = if (active) NeonCyan.copy(alpha = 0.7f) else GlassBorder,
                    shape = RoundedCornerShape(10.dp),
                  )
                  .pressableScale(pressedScale = 0.96f) { logFilterSlot = slot }
                  .padding(vertical = 6.dp)
                  .testTag("log_filter_$label"),
              contentAlignment = Alignment.Center,
            ) {
              Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (active) TextPrimary else TextSecondary,
              )
            }
          }
        }

        val filteredLogs =
          remember(logs, logFilterSlot) {
            val base = if (logFilterSlot < 0) logs else logs.filter { it.tabIndex == logFilterSlot }
            base.asReversed()
          }

        if (filteredLogs.isEmpty()) {
          Box(
            modifier =
              Modifier
                .fillMaxSize()
                .appleGlassSurface(
                  shape = RoundedCornerShape(16.dp),
                  tier = profile.tier,
                  tintColor = DeepSpaceCard,
                  borderColor = GlassBorder,
                ),
            contentAlignment = Alignment.Center,
          ) {
            Text(
              text = "No logs recorded yet",
              style = MaterialTheme.typography.bodyMedium,
              color = TextMuted,
            )
          }
        } else {
          LazyColumn(
            modifier =
              Modifier
                .fillMaxSize()
                .appleGlassSurface(
                  shape = RoundedCornerShape(16.dp),
                  tier = profile.tier,
                  tintColor = DeepSpaceCard,
                  borderColor = GlassBorder,
                )
                .padding(10.dp)
                .testTag("live_logs_list"),
            verticalArrangement = Arrangement.spacedBy(5.dp),
          ) {
            items(filteredLogs, key = { it.id }) { line ->
              Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Text(
                  text = "[${line.timestamp}] T${line.tabIndex + 1}",
                  style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFont),
                  color = NeonOrange,
                )
                Text(
                  text = line.message,
                  style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFont),
                  color = TextPrimary,
                )
              }
            }
          }
        }
      }
    }
  }

  if (confirmClearDialog) {
    AlertDialog(
      onDismissRequest = { confirmClearDialog = false },
      containerColor = DeepSpaceCard,
      title = { Text("Clear Saved Vault?", color = TextPrimary) },
      text = {
        Text(
          "This deletes all saved Meta account credentials from local storage.",
          color = TextSecondary,
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            confirmClearDialog = false
            onClearVault()
          }
        ) {
          Text("Clear", color = NeonRed)
        }
      },
      dismissButton = {
        TextButton(onClick = { confirmClearDialog = false }) {
          Text("Cancel", color = TextSecondary)
        }
      },
    )
  }
}

@Composable
private fun VaultAccountCard(
  account: VaultAccount,
  timeStep: Long,
  secsLeft: Int,
  onCopy: (String, String) -> Unit,
) {
  val profile = LocalPerformanceProfile.current
  // Recompute HMAC-SHA1 only when the 30s TOTP window changes
  val code = remember(account.twoFaKey, timeStep) {
    TotpCodeGenerator.generateCode(account.twoFaKey, timeStep * 30_000L)
  }
  var copiedField by remember { mutableStateOf<String?>(null) }

  LaunchedEffect(copiedField) {
    if (copiedField != null) {
      delay(1300L)
      copiedField = null
    }
  }

  Column(
    modifier =
      Modifier
        .fillMaxWidth()
        .appleGlassSurface(
          shape = RoundedCornerShape(16.dp),
          tier = profile.tier,
          tintColor = DeepSpaceCard,
          borderColor = GlassBorder,
        )
        .padding(12.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Column(
        modifier =
          Modifier
            .weight(1f)
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = account.phone.isNotBlank()) {
              copiedField = "phone"
              onCopy("Number", account.phone)
            }
            .padding(vertical = 2.dp),
      ) {
        Text(
          text = account.phone.ifBlank { "No phone" },
          style = MaterialTheme.typography.titleMedium,
          color = TextPrimary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        val countryOpt = CountryOption.fromCode(account.country)
        Text(
          text = "${countryOpt.flag} ${countryOpt.code} • ${account.username.ifBlank { account.email }}",
          style = MaterialTheme.typography.bodySmall,
          color = TextSecondary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }

      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        IconButton(
          onClick = {
            if (account.phone.isNotBlank()) {
              copiedField = "phone"
              onCopy("Number", account.phone)
            }
          },
          enabled = account.phone.isNotBlank(),
          modifier = Modifier.size(48.dp).testTag("copy_phone_button"),
        ) {
          Icon(
            imageVector = if (copiedField == "phone") Icons.Default.Check else Icons.Default.ContentCopy,
            contentDescription = stringResource(R.string.cd_copy_phone),
            tint =
              when {
                copiedField == "phone" -> NeonGreen
                account.phone.isNotBlank() -> TextSecondary
                else -> TextMuted
              },
            modifier = Modifier.size(16.dp),
          )
        }

        // Live TOTP Pill
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier =
            Modifier
              .clip(RoundedCornerShape(10.dp))
              .background(NeonCyan.copy(alpha = 0.14f))
              .border(1.dp, NeonCyan.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
              .pressableScale(pressedScale = 0.95f) {
                copiedField = "totp"
                onCopy("TOTP", code)
              }
              .padding(horizontal = 10.dp, vertical = 6.dp)
              .testTag("copy_totp_button"),
        ) {
          Text(
            text = "$code (${secsLeft}s)",
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFont),
            color = if (copiedField == "totp") NeonGreen else NeonCyan,
            fontWeight = FontWeight.Bold,
          )
        }
      }
    }

    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        text = "2FA: ${account.twoFaKey}",
        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFont),
        color = NeonGreen,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier =
          Modifier
            .weight(1f)
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = account.twoFaKey.isNotBlank()) {
              copiedField = "2fa"
              onCopy("2FA Key", account.twoFaKey)
            }
            .padding(vertical = 4.dp),
      )
      IconButton(
        onClick = {
          if (account.twoFaKey.isNotBlank()) {
            copiedField = "2fa"
            onCopy("2FA Key", account.twoFaKey)
          }
        },
        enabled = account.twoFaKey.isNotBlank(),
        modifier = Modifier.size(48.dp).testTag("copy_2fa_button"),
      ) {
        Icon(
          imageVector = if (copiedField == "2fa") Icons.Default.Check else Icons.Default.ContentCopy,
          contentDescription = stringResource(R.string.cd_copy_2fa),
          tint = if (copiedField == "2fa") NeonGreen else TextSecondary,
          modifier = Modifier.size(16.dp),
        )
      }
    }
  }
}

@Composable
private fun SubSegmentButton(
  label: String,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Box(
    modifier =
      modifier
        .heightIn(min = 42.dp)
        .clip(RoundedCornerShape(11.dp))
        .background(
          if (selected) {
            Brush.horizontalGradient(
              listOf(NeonPurple.copy(alpha = 0.36f), NeonCyan.copy(alpha = 0.24f))
            )
          } else {
            Brush.horizontalGradient(listOf(Color.Transparent, Color.Transparent))
          }
        )
        .then(
          if (selected) {
            Modifier.border(1.dp, NeonPurple.copy(alpha = 0.7f), RoundedCornerShape(11.dp))
          } else {
            Modifier
          }
        )
        .pressableScale(pressedScale = 0.96f, onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 8.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.titleSmall,
      color = if (selected) TextPrimary else TextSecondary,
    )
  }
}
