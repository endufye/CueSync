package org.cuesync.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.cuesync.app.BuildConfig
import org.cuesync.app.R
import org.cuesync.app.core.AppConfig
import org.cuesync.app.core.AppPrefs
import org.cuesync.app.ui.theme.CueColors
import org.cuesync.app.ui.theme.NeonCard
import java.util.Locale

@Composable
fun SettingsScreen(
    config: AppConfig,
    onSelectLanguage: (String) -> Unit,
    onSaveRelayUrl: (String) -> Boolean
) {
    val context = LocalContext.current
    var relayDraft by remember(config.relayUrl) { mutableStateOf(config.relayUrl) }
    var validationError by remember { mutableStateOf(false) }

    val savedToast = stringResource(R.string.settings_relay_saved)

    val draftTrimmed = relayDraft.trim()
    val draftLower = draftTrimmed.lowercase(Locale.US)

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(CueColors.BgObsidian),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column {
                Text(
                    text = stringResource(R.string.settings_title),
                    color = CueColors.TextPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.settings_subtitle),
                    color = CueColors.TextSecondary,
                    fontSize = 13.sp
                )
            }
        }

        // Language section
        item {
            NeonCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Translate,
                        contentDescription = null,
                        tint = CueColors.NeonCyan,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = stringResource(R.string.settings_language_section),
                        color = CueColors.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = stringResource(R.string.settings_language_desc),
                    color = CueColors.TextSecondary,
                    fontSize = 13.sp
                )

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    LanguageToggleButton(
                        label = stringResource(R.string.lang_en),
                        selected = config.languageCode == AppPrefs.LANG_EN,
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectLanguage(AppPrefs.LANG_EN) }
                    )
                    LanguageToggleButton(
                        label = stringResource(R.string.lang_ru),
                        selected = config.languageCode == AppPrefs.LANG_RU,
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectLanguage(AppPrefs.LANG_RU) }
                    )
                }
            }
        }

        // Relay Server URL section
        item {
            NeonCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Dns,
                        contentDescription = null,
                        tint = CueColors.NeonViolet,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = stringResource(R.string.settings_relay_section),
                        color = CueColors.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = stringResource(R.string.settings_relay_desc),
                    color = CueColors.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedTextField(
                    value = relayDraft,
                    onValueChange = {
                        relayDraft = it
                        validationError = false
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    isError = validationError,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.settings_relay_hint),
                            color = CueColors.TextSecondary.copy(alpha = 0.6f)
                        )
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done
                    ),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CueColors.NeonCyan,
                        unfocusedBorderColor = CueColors.BorderSubtle,
                        errorBorderColor = CueColors.NeonRed,
                        focusedTextColor = CueColors.TextPrimary,
                        unfocusedTextColor = CueColors.TextPrimary,
                        cursorColor = CueColors.NeonCyan
                    )
                )

                Spacer(modifier = Modifier.height(8.dp))

                val (hintText, hintColor) = when {
                    validationError -> stringResource(R.string.settings_relay_invalid) to CueColors.NeonRed
                    draftTrimmed.isEmpty() -> stringResource(R.string.settings_relay_empty_note) to CueColors.TextSecondary
                    draftLower.startsWith("wss://") -> stringResource(R.string.settings_relay_ok_tls) to CueColors.NeonGreen
                    draftLower.startsWith("ws://") -> stringResource(R.string.settings_relay_warning_plain) to CueColors.NeonAmber
                    else -> stringResource(R.string.settings_relay_invalid) to CueColors.NeonAmber
                }

                Text(
                    text = hintText,
                    color = hintColor,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            if (onSaveRelayUrl(relayDraft)) {
                                validationError = false
                                Toast.makeText(context, savedToast, Toast.LENGTH_SHORT).show()
                            } else {
                                validationError = true
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CueColors.NeonCyan,
                            contentColor = CueColors.BgObsidian
                        )
                    ) {
                        Text(
                            text = stringResource(R.string.settings_relay_save),
                            fontWeight = FontWeight.Bold
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            relayDraft = ""
                            validationError = false
                            onSaveRelayUrl("")
                            Toast.makeText(context, savedToast, Toast.LENGTH_SHORT).show()
                        },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, CueColors.BorderSubtle),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.TextSecondary)
                    ) {
                        Text(text = stringResource(R.string.settings_relay_reset))
                    }
                }
            }
        }

        // About section
        item {
            NeonCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = CueColors.NeonGreen,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = stringResource(R.string.settings_about_section),
                        color = CueColors.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = stringResource(
                        R.string.settings_version_label,
                        BuildConfig.VERSION_NAME,
                        BuildConfig.VERSION_CODE
                    ),
                    color = CueColors.TextPrimary,
                    fontSize = 13.sp
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(
                        R.string.settings_package_label,
                        BuildConfig.APPLICATION_ID
                    ),
                    color = CueColors.TextSecondary,
                    fontSize = 13.sp
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.settings_privacy_note),
                    color = CueColors.NeonGreen,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
            }
        }
    }
}

@Composable
private fun LanguageToggleButton(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    if (selected) {
        Button(
            onClick = onClick,
            modifier = modifier,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = CueColors.NeonCyan,
                contentColor = CueColors.BgObsidian
            )
        ) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = label, fontWeight = FontWeight.Bold)
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            modifier = modifier,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, CueColors.BorderSubtle),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.TextPrimary)
        ) {
            Text(text = label, fontWeight = FontWeight.Medium)
        }
    }
}
