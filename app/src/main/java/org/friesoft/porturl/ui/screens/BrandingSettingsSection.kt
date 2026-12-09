package org.friesoft.porturl.ui.screens

import android.graphics.Color as AndroidColor
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import org.friesoft.porturl.R
import org.friesoft.porturl.client.model.Branding
import org.friesoft.porturl.client.model.BrandingUpdateRequest
import org.friesoft.porturl.client.model.IconCatalogEntry
import org.friesoft.porturl.ui.components.DefaultPortUrlLogo
import org.friesoft.porturl.ui.theme.PortUrlThemeDefaults
import org.friesoft.porturl.ui.theme.predefinedThemeList
import org.friesoft.porturl.ui.theme.quickCustomSwatches
import java.util.Locale

private enum class BrandColorMode {
    NONE,
    PREDEFINED,
    CUSTOM
}

private const val DEFAULT_BRAND_HEX = "#4F46E5"

private fun colorToHex(color: Color): String {
    val rgb = color.toArgb() and 0xFFFFFF
    return String.format(Locale.ROOT, "#%06X", rgb)
}

private fun parseHexColor(hex: String?): Color {
    if (hex.isNullOrBlank()) return Color(0xFF4F46E5)
    return runCatching { Color(AndroidColor.parseColor(hex.trim())) }
        .getOrDefault(Color(0xFF4F46E5))
}

private fun resolveLogoUrl(rawLogo: String?, backendUrl: String): String? {
    if (rawLogo.isNullOrBlank()) return null
    val trimmed = rawLogo.trim()
    return when {
        trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
        trimmed.startsWith("/") -> "${backendUrl.trimEnd('/')}$trimmed"
        else -> "${backendUrl.trimEnd('/')}/api/images/$trimmed"
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BrandingSettingsSection(
    branding: Branding?,
    backendUrl: String,
    isSaving: Boolean,
    isUploadingLogo: Boolean,
    iconCatalogResults: List<IconCatalogEntry>,
    isSearchingIcons: Boolean,
    onSearchIcons: (String) -> Unit,
    onUploadLogo: (Uri, (String) -> Unit) -> Unit,
    onFetchCatalogIcon: (IconCatalogEntry, (String, String?) -> Unit) -> Unit,
    onSaveBranding: (BrandingUpdateRequest, () -> Unit) -> Unit,
    onResetBranding: (() -> Unit) -> Unit
) {
    val isDark = PortUrlThemeDefaults.extendedColors.isDark
    val isBusy = isSaving || isUploadingLogo

    val serverName = if (branding?.customized == true) branding.name.orEmpty() else ""
    val serverDefaultName = branding?.defaultName?.takeIf { it.isNotBlank() } ?: "porturl"
    val serverLogo = branding?.logo?.takeIf { it.isNotBlank() }
    val serverLogoUrl = resolveLogoUrl(branding?.logoUrl ?: serverLogo, backendUrl)
    val serverColorMode = when (branding?.colorSource) {
        Branding.ColorSource.PREDEFINED -> BrandColorMode.PREDEFINED
        Branding.ColorSource.CUSTOM -> BrandColorMode.CUSTOM
        null -> BrandColorMode.NONE
    }
    val serverPalette = branding?.predefinedPalette?.takeIf { it.isNotBlank() }
        ?: predefinedThemeList.first().id
    val serverCustomHex = branding?.customColor?.takeIf { it.isNotBlank() } ?: DEFAULT_BRAND_HEX
    val serverAllowOverride = branding?.allowUserColorOverride ?: true

    var nameDraft by remember(branding) { mutableStateOf<String?>(null) }
    var logoDraft by remember(branding) { mutableStateOf<Pair<String?, String?>?>(null) }
    var colorModeDraft by remember(branding) { mutableStateOf<BrandColorMode?>(null) }
    var paletteDraft by remember(branding) { mutableStateOf<String?>(null) }
    var customHexDraft by remember(branding) { mutableStateOf<String?>(null) }
    var allowOverrideDraft by remember(branding) { mutableStateOf<Boolean?>(null) }

    var showIconCatalog by remember { mutableStateOf(false) }
    var showColorPicker by remember { mutableStateOf(false) }

    val nameInput = nameDraft ?: serverName
    val currentLogoValue = if (logoDraft != null) logoDraft!!.first else serverLogo
    val currentPreviewUrl = if (logoDraft != null) logoDraft!!.second else serverLogoUrl
    val currentColorMode = colorModeDraft ?: serverColorMode
    val currentPalette = paletteDraft ?: serverPalette
    val currentCustomHex = customHexDraft ?: serverCustomHex
    val currentCustomColor = parseHexColor(currentCustomHex)
    val currentAllowOverride = allowOverrideDraft ?: serverAllowOverride

    val dirty = nameDraft != null ||
        logoDraft != null ||
        colorModeDraft != null ||
        paletteDraft != null ||
        customHexDraft != null ||
        allowOverrideDraft != null

    val clearDrafts = {
        nameDraft = null
        logoDraft = null
        colorModeDraft = null
        paletteDraft = null
        customHexDraft = null
        allowOverrideDraft = null
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
        onResult = { uri ->
            if (uri != null) {
                onUploadLogo(uri) { filename ->
                    logoDraft = filename to resolveLogoUrl(filename, backendUrl)
                }
            }
        }
    )

    if (showIconCatalog) {
        IconCatalogDialog(
            initialQuery = nameInput.trim(),
            results = iconCatalogResults,
            isSearching = isSearchingIcons,
            onSearch = onSearchIcons,
            onSelect = { entry ->
                showIconCatalog = false
                onFetchCatalogIcon(entry) { filename, previewUrl ->
                    logoDraft = filename to (resolveLogoUrl(previewUrl ?: filename, backendUrl))
                }
            },
            onDismiss = { showIconCatalog = false }
        )
    }

    if (showColorPicker) {
        ColorPickerDialog(
            initialColor = currentCustomColor,
            onDismiss = { showColorPicker = false },
            onColorSelected = { chosen ->
                customHexDraft = colorToHex(chosen)
                showColorPicker = false
            }
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle(stringResource(id = R.string.settings_branding_title))

        Text(
            text = stringResource(id = R.string.settings_branding_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        OutlinedTextField(
            value = nameInput,
            onValueChange = { nameDraft = it },
            label = { Text(stringResource(id = R.string.settings_branding_name_label)) },
            placeholder = { Text(serverDefaultName) },
            supportingText = {
                Text(stringResource(id = R.string.settings_branding_name_hint, serverDefaultName))
            },
            singleLine = true,
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth()
        )

        // Logo & Preview
        Text(
            text = stringResource(id = R.string.settings_branding_logo_label),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = PortUrlThemeDefaults.extendedColors.cardContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (currentPreviewUrl != null) {
                        SubcomposeAsyncImage(
                            model = ImageRequest.Builder(LocalContext.current)
                                .data(currentPreviewUrl)
                                .crossfade(true)
                                .build(),
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(8.dp)),
                            loading = { DefaultPortUrlLogo(size = 38.dp) },
                            error = { DefaultPortUrlLogo(size = 38.dp) }
                        )
                    } else {
                        DefaultPortUrlLogo(size = 38.dp)
                    }
                    if (isUploadingLogo) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    }
                }

                Text(
                    text = nameInput.trim().ifBlank { serverDefaultName },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = { imagePickerLauncher.launch("image/*") },
                enabled = !isBusy
            ) {
                Icon(
                    imageVector = Icons.Default.Upload,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(id = R.string.settings_branding_upload_logo))
            }

            OutlinedButton(
                onClick = { showIconCatalog = true },
                enabled = !isBusy
            ) {
                Icon(
                    imageVector = Icons.Default.Apps,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(id = R.string.app_detail_browse_icons))
            }

            if (currentPreviewUrl != null) {
                TextButton(
                    onClick = { logoDraft = null to null },
                    enabled = !isBusy
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(id = R.string.settings_branding_use_default_icon),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))

        // Default Color Scheme
        Text(
            text = stringResource(id = R.string.settings_branding_color_scheme_label),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )

        Column {
            BrandColorMode.entries.forEach { mode ->
                val label = when (mode) {
                    BrandColorMode.NONE -> stringResource(id = R.string.settings_branding_color_none)
                    BrandColorMode.PREDEFINED -> stringResource(id = R.string.color_source_predefined)
                    BrandColorMode.CUSTOM -> stringResource(id = R.string.color_source_custom)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = !isBusy) { colorModeDraft = mode }
                        .padding(vertical = 4.dp)
                ) {
                    RadioButton(
                        selected = currentColorMode == mode,
                        onClick = { colorModeDraft = mode },
                        enabled = !isBusy
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = label)
                }

                if (currentColorMode == mode) {
                    when (mode) {
                        BrandColorMode.PREDEFINED -> {
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 44.dp, top = 4.dp, bottom = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                predefinedThemeList.forEach { palette ->
                                    val preview = if (isDark) palette.dark else palette.light
                                    val selected = currentPalette.equals(palette.id, ignoreCase = true)
                                    Surface(
                                        onClick = { if (!isBusy) paletteDraft = palette.id },
                                        shape = RoundedCornerShape(12.dp),
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.primaryContainer
                                        } else {
                                            PortUrlThemeDefaults.extendedColors.cardContainer
                                        },
                                        border = BorderStroke(
                                            width = if (selected) 2.dp else 1.dp,
                                            color = if (selected) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.outlineVariant
                                            }
                                        )
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(20.dp)
                                                    .clip(CircleShape)
                                                    .background(preview.primary)
                                                    .border(1.5.dp, preview.surface, CircleShape),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                if (selected) {
                                                    Icon(
                                                        imageVector = Icons.Default.Check,
                                                        contentDescription = null,
                                                        tint = preview.onPrimary,
                                                        modifier = Modifier.size(13.dp)
                                                    )
                                                }
                                            }
                                            Text(
                                                text = paletteDisplayName(palette.id),
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                color = if (selected) {
                                                    MaterialTheme.colorScheme.onPrimaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        BrandColorMode.CUSTOM -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 44.dp, top = 4.dp, bottom = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                    itemVerticalAlignment = Alignment.CenterVertically
                                ) {
                                    quickCustomSwatches.forEach { swatch ->
                                        val isSelected = currentCustomColor.toArgb() == swatch.toArgb()
                                        Box(
                                            modifier = Modifier
                                                .size(32.dp)
                                                .clip(CircleShape)
                                                .background(swatch)
                                                .border(
                                                    width = if (isSelected) 2.5.dp else 1.dp,
                                                    color = if (isSelected) {
                                                        MaterialTheme.colorScheme.onSurface
                                                    } else {
                                                        MaterialTheme.colorScheme.outlineVariant
                                                    },
                                                    shape = CircleShape
                                                )
                                                .clickable(enabled = !isBusy) {
                                                    customHexDraft = colorToHex(swatch)
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (isSelected) {
                                                Icon(
                                                    imageVector = Icons.Default.Check,
                                                    contentDescription = null,
                                                    tint = Color.White,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                    }

                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .background(currentCustomColor)
                                            .border(1.5.dp, MaterialTheme.colorScheme.outline, CircleShape)
                                            .clickable(enabled = !isBusy) { showColorPicker = true },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Colorize,
                                            contentDescription = stringResource(id = R.string.settings_color_pick_custom),
                                            tint = if (currentCustomColor.luminance() > 0.5f) Color.Black else Color.White,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }

                                Text(
                                    text = currentCustomHex,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        BrandColorMode.NONE -> Unit
                    }
                }
            }
        }

        if (currentColorMode != BrandColorMode.NONE) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = !isBusy) { allowOverrideDraft = !currentAllowOverride }
                    .padding(vertical = 4.dp)
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = stringResource(id = R.string.settings_branding_allow_user_override),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = stringResource(id = R.string.settings_branding_allow_user_override_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = currentAllowOverride,
                    onCheckedChange = { allowOverrideDraft = it },
                    enabled = !isBusy
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(
                onClick = { onResetBranding(clearDrafts) },
                enabled = !isBusy && (branding?.customized == true || dirty)
            ) {
                Text(stringResource(id = R.string.settings_branding_reset))
            }

            Button(
                onClick = {
                    val trimmedName = nameInput.trim()
                    val request = BrandingUpdateRequest(
                        name = trimmedName.ifBlank { null },
                        logo = currentLogoValue ?: "",
                        colorSource = when (currentColorMode) {
                            BrandColorMode.NONE -> null
                            BrandColorMode.PREDEFINED -> "predefined"
                            BrandColorMode.CUSTOM -> "custom"
                        },
                        predefinedPalette = if (currentColorMode == BrandColorMode.PREDEFINED) currentPalette else null,
                        customColor = if (currentColorMode == BrandColorMode.CUSTOM) currentCustomHex else null,
                        allowUserColorOverride = currentAllowOverride
                    )
                    onSaveBranding(request, clearDrafts)
                },
                enabled = !isBusy && dirty
            ) {
                if (isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Text(stringResource(id = R.string.save))
                }
            }
        }
    }
}
