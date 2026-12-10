package org.friesoft.porturl.ui.screens

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Switch
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.skydoves.colorpicker.compose.BrightnessSlider
import com.github.skydoves.colorpicker.compose.HsvColorPicker
import com.github.skydoves.colorpicker.compose.rememberColorPickerController
import kotlinx.coroutines.flow.collectLatest
import org.friesoft.porturl.Language
import org.friesoft.porturl.R
import org.friesoft.porturl.data.model.ColorSource
import org.friesoft.porturl.data.model.CustomColors
import org.friesoft.porturl.data.model.ThemeMode
import org.friesoft.porturl.data.model.UserPreferences
import org.friesoft.porturl.data.model.VpnConfig
import org.friesoft.porturl.data.model.VpnProvider
import org.friesoft.porturl.data.network.VpnController
import org.friesoft.porturl.data.network.VpnEnvironmentStatus
import org.friesoft.porturl.data.repository.TelemetryInfo
import org.friesoft.porturl.ui.components.PortUrlTopAppBar
import org.friesoft.porturl.ui.navigation.Navigator
import org.friesoft.porturl.ui.theme.PortUrlThemeDefaults
import org.friesoft.porturl.ui.theme.predefinedThemeList
import org.friesoft.porturl.ui.theme.quickCustomSwatches
import org.friesoft.porturl.viewmodels.SettingsViewModel
import org.friesoft.porturl.viewmodels.ValidationState
import kotlin.system.exitProcess

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    navigator: Navigator,
    viewModel: SettingsViewModel = hiltViewModel(),
    onExitDemoMode: () -> Unit = {}
) {
    val userPreferences by viewModel.userPreferences.collectAsStateWithLifecycle()
    val vpnConfig by viewModel.vpnConfig.collectAsStateWithLifecycle()
    val vpnEnvironment by viewModel.vpnEnvironment.collectAsStateWithLifecycle()
    val backendStatus by viewModel.backendStatus.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val validationState by viewModel.validationState.collectAsStateWithLifecycle()
    val settingsState by viewModel.settingState.collectAsStateWithLifecycle()
    val isAdmin by viewModel.isAdmin.collectAsStateWithLifecycle()
    val isDemoMode by viewModel.isDemoMode.collectAsStateWithLifecycle()
    val backendUrl by viewModel.backendUrl.collectAsStateWithLifecycle(
        initialValue = org.friesoft.porturl.data.repository.SettingsRepository.DEFAULT_BACKEND_URL
    )
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var showRestartDialog by remember { mutableStateOf(false) }
    var showImportWarning by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshVpnEnvironment()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // File picker for import
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
        onResult = { uri ->
            android.util.Log.d("SettingsScreen", "Import result URI: $uri")
            uri?.let {
                try {
                    context.contentResolver.openInputStream(it)?.use { stream ->
                        val yaml = stream.bufferedReader().readText()
                        android.util.Log.d("SettingsScreen", "File read successfully, length: ${yaml.length}")
                        viewModel.importData(yaml)
                    }
                } catch (e: Exception) {
                    android.util.Log.e("SettingsScreen", "Error reading file", e)
                }
            }
        }
    )

    // File saver for export
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/x-yaml"),
        onResult = { uri ->
            uri?.let {
                viewModel.exportData { yaml ->
                    context.contentResolver.openOutputStream(it)?.use { stream ->
                        stream.write(yaml.toByteArray())
                    }
                }
            }
        }
    )

    if (showRestartDialog) {
        AlertDialog(
            onDismissRequest = { showRestartDialog = false },
            title = { Text(stringResource(id = R.string.settings_restart_dialog_title)) },
            text = { Text(stringResource(id = R.string.settings_restart_dialog_text)) },
            confirmButton = {
                Button(onClick = {
                    val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
                    intent?.addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    intent?.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    exitProcess(0)
                }) {
                    Text(stringResource(id = R.string.settings_restart_button))
                }
            },
            dismissButton = {
                TextButton(onClick = { showRestartDialog = false }) {
                    Text(stringResource(id = R.string.cancel))
                }
            }
        )
    }

    if (showImportWarning) {
        AlertDialog(
            onDismissRequest = { showImportWarning = false },
            title = { Text(stringResource(id = R.string.settings_admin_import_warning_title)) },
            text = { Text(stringResource(id = R.string.settings_admin_import_warning_text)) },
            confirmButton = {
                Button(
                    onClick = {
                        showImportWarning = false
                        importLauncher.launch(arrayOf("application/x-yaml", "application/yaml", "text/yaml", "*/*"))
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(stringResource(id = R.string.ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportWarning = false }) {
                    Text(stringResource(id = R.string.cancel))
                }
            }
        )
    }


    LaunchedEffect(validationState) {
        if (validationState == ValidationState.SUCCESS) {
            viewModel.resetValidationState()
            navigator.goBack()
        }
    }

    LaunchedEffect(Unit) {
        viewModel.userMessage.collectLatest { message ->
            snackbarHostState.showSnackbar(message)
            viewModel.resetValidationState()
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                PortUrlTopAppBar(
                    title = { Text(stringResource(id = R.string.settings_title)) },
                    navigationIcon = {
                        IconButton(onClick = { navigator.goBack() }) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(    id = R.string.back_description)
                            )
                        }
                    }
                )
            }
        ) { paddingValues ->
            userPreferences?.let { prefs ->
                LazyVerticalStaggeredGrid(
                    columns = StaggeredGridCells.Adaptive(minSize = 400.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(paddingValues)
                        .padding(horizontal = 16.dp),
                    verticalItemSpacing = 16.dp,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    item(span = StaggeredGridItemSpan.FullLine) {
                        Spacer(modifier = Modifier.height(0.dp))
                    }

                    if (isDemoMode) {
                        item {
                            SettingsSection {
                                DemoModeSettings(
                                    onResetDemoData = { viewModel.resetDemoData() },
                                    onExitDemoMode = onExitDemoMode
                                )
                            }
                        }
                    }

                    item {
                        SettingsSection {
                            if (isDemoMode) {
                                DemoDisabledServerSettings(onExitDemoMode = onExitDemoMode)
                            } else {
                                ServerSettings(viewModel = viewModel)
                            }
                        }
                    }
                    item {
                        SettingsSection {
                            if (isDemoMode) {
                                DemoDisabledVpnSettings()
                            } else {
                                VpnSettings(
                                    vpnConfig = vpnConfig,
                                    vpnEnvironment = vpnEnvironment,
                                    backendStatus = backendStatus,
                                    onSaveVpnConfig = { viewModel.saveVpnConfig(it) },
                                    onTestConnect = { viewModel.testVpnConnect(it) },
                                    onTestDisconnect = { viewModel.testVpnDisconnect(it) },
                                    onRefreshEnvironment = { viewModel.refreshVpnEnvironment() },
                                    onOpenVpnApp = { viewModel.openVpnApp(it) },
                                    onOpenVpnAppAndConnect = { provider, config ->
                                        viewModel.openVpnAppAndConnect(provider, config)
                                    },
                                    onOpenVpnAppSettings = { viewModel.openVpnAppSettings(it) },
                                    onOpenAppSettings = { viewModel.openAppPermissionSettings() }
                                )
                            }
                        }
                    }
                    item {
                        SettingsSection {
                            ThemeSettings(
                                selectedThemeMode = prefs.themeMode,
                                onThemeModeSelected = { viewModel.saveThemeMode(it) },
                                translucentBackground = prefs.translucentBackground,
                                onTranslucentBackgroundChange = { viewModel.saveTranslucentBackground(it) }
                            )
                        }
                    }
                    item {
                        SettingsSection {
                            ColorSettings(
                                userPreferences = prefs,
                                branding = settingsState.brandingInfo,
                                onColorSourceSelected = { viewModel.saveColorSource(it) },
                                onPredefinedColorSelected = { viewModel.savePredefinedColorName(it) },
                                onCustomColorsSelected = { viewModel.saveCustomColors(it) },
                                onClearColorPreference = { viewModel.clearColorPreference() }
                            )
                        }
                    }
                    item {
                        SettingsSection {
                            LanguageSettings(
                                currentLanguage = settingsState.selectedLanguage,
                                availableLanguages = settingsState.availableLanguages,
                                onLanguageSelected = {
                                    viewModel.changeLanguage(it)
                                    (context as? Activity)?.recreate()
                                }
                            )
                        }
                    }
                    item {
                        SettingsSection {
                            if (isDemoMode) {
                                DemoDisabledTelemetrySettings()
                            } else {
                                TelemetrySettings(
                                    telemetryEnabled = prefs.telemetryEnabled,
                                    telemetryInfo = settingsState.telemetryInfo,
                                    onTelemetryEnabledChange = {
                                        viewModel.saveTelemetryEnabled(it)
                                        showRestartDialog = true
                                    }
                                )
                            }
                        }
                    }
                    if (isAdmin) {
                        item {
                            SettingsSection {
                                BrandingSettingsSection(
                                    branding = settingsState.branding,
                                    backendUrl = backendUrl,
                                    isSaving = settingsState.isSavingBranding,
                                    isUploadingLogo = settingsState.isUploadingBrandingLogo,
                                    iconCatalogResults = settingsState.brandingIconCatalogResults,
                                    isSearchingIcons = settingsState.isSearchingBrandingIcons,
                                    onSearchIcons = { viewModel.searchBrandingIcons(it) },
                                    onUploadLogo = { uri, onUploaded ->
                                        viewModel.uploadBrandingLogo(uri, onUploaded)
                                    },
                                    onFetchCatalogIcon = { entry, onFetched ->
                                        viewModel.fetchBrandingCatalogIcon(entry, onFetched)
                                    },
                                    onSaveBranding = { request, onSaved ->
                                        viewModel.saveBranding(request, onSaved)
                                    },
                                    onResetBranding = { onReset ->
                                        viewModel.resetBranding(onReset)
                                    }
                                )
                            }
                        }
                        item {
                            SettingsSection {
                                AdminOperations(
                                    onExportClick = { exportLauncher.launch("porturl_export.yaml") },
                                    onImportClick = { showImportWarning = true }
                                )
                            }
                        }
                    }

                    item(span = StaggeredGridItemSpan.FullLine) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = stringResource(id = R.string.settings_app_version, settingsState.appVersion),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (settingsState.isDebugBuild) {
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = stringResource(id = R.string.settings_app_debug_label),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                if (settingsState.isPlayStore) {
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = stringResource(id = R.string.settings_app_play_store_label),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }

                    item(span = StaggeredGridItemSpan.FullLine) {
                        Spacer(modifier = Modifier.height(16.dp))
                    }
                }
            } ?: Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
    }
}

@Composable
private fun SettingsSection(content: @Composable () -> Unit) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            content()
        }
    }
}

@Composable
internal fun SectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(bottom = 8.dp)
    )
}

@Composable
private fun ThemeSettings(
    selectedThemeMode: ThemeMode,
    onThemeModeSelected: (ThemeMode) -> Unit,
    translucentBackground: Boolean,
    onTranslucentBackgroundChange: (Boolean) -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val resolvedSystemLabel = if (systemDark) {
        stringResource(id = R.string.theme_mode_dark)
    } else {
        stringResource(id = R.string.theme_mode_light)
    }

    Column {
        SectionTitle(stringResource(id = R.string.settings_appearance_title))
        ThemeMode.entries.forEach { themeMode ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onThemeModeSelected(themeMode) }
                    .padding(vertical = 6.dp)
            ) {
                RadioButton(
                    selected = selectedThemeMode == themeMode,
                    onClick = { onThemeModeSelected(themeMode) }
                )
                Spacer(modifier = Modifier.width(8.dp))
                val themeName = when (themeMode) {
                    ThemeMode.SYSTEM -> stringResource(
                        id = R.string.theme_mode_system_resolved,
                        resolvedSystemLabel
                    )
                    ThemeMode.LIGHT -> stringResource(id = R.string.theme_mode_light)
                    ThemeMode.DARK -> stringResource(id = R.string.theme_mode_dark)
                }
                Text(text = themeName)
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable { onTranslucentBackgroundChange(!translucentBackground) }
                .padding(vertical = 8.dp)
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = stringResource(id = R.string.settings_translucent_background_label)
                )
                Text(
                    text = stringResource(id = R.string.settings_translucent_background_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = translucentBackground,
                onCheckedChange = onTranslucentBackgroundChange
            )
        }
    }
}

@Composable
internal fun paletteDisplayName(paletteId: String): String = when (paletteId) {
    "Default" -> stringResource(id = R.string.palette_default)
    "Ocean" -> stringResource(id = R.string.palette_ocean)
    "Forest" -> stringResource(id = R.string.palette_forest)
    "Sunset" -> stringResource(id = R.string.palette_sunset)
    "Rose" -> stringResource(id = R.string.palette_rose)
    "Monochrome" -> stringResource(id = R.string.palette_monochrome)
    else -> paletteId
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ColorSettings(
    userPreferences: UserPreferences,
    branding: org.friesoft.porturl.data.repository.BrandingInfo?,
    onColorSourceSelected: (ColorSource) -> Unit,
    onPredefinedColorSelected: (String) -> Unit,
    onCustomColorsSelected: (CustomColors) -> Unit,
    onClearColorPreference: () -> Unit
) {
    var showDialog by remember { mutableStateOf(false) }
    val primaryColor = MaterialTheme.colorScheme.primary
    val isDark = PortUrlThemeDefaults.extendedColors.isDark
    val activeCustomColor = userPreferences.customColors?.let { Color(it.primary) } ?: primaryColor
    val colorLockedByBranding = branding?.locksUserColorOverride == true
    val brandHasColorScheme = branding?.hasColorScheme == true

    fun saveCustomSeed(color: Color) {
        val argb = color.toArgb()
        onCustomColorsSelected(
            CustomColors(primary = argb, secondary = argb, tertiary = argb)
        )
    }

    if (showDialog && !colorLockedByBranding) {
        ColorPickerDialog(
            initialColor = activeCustomColor,
            onDismiss = { showDialog = false },
            onColorSelected = { newColor ->
                saveCustomSeed(newColor)
                showDialog = false
            }
        )
    }

    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            SectionTitle(stringResource(id = R.string.settings_color_title))
            if (brandHasColorScheme && !colorLockedByBranding && userPreferences.hasCustomColorPreference) {
                TextButton(onClick = onClearColorPreference) {
                    Text(stringResource(id = R.string.settings_color_use_brand_default))
                }
            }
        }

        if (colorLockedByBranding) {
            Text(
                text = stringResource(id = R.string.settings_color_locked_by_branding),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
            return
        }

        ColorSource.entries.forEach { colorSource ->
            val onSelectSource = {
                if (colorSource == ColorSource.CUSTOM && userPreferences.customColors == null) {
                    saveCustomSeed(primaryColor)
                }
                onColorSourceSelected(colorSource)
            }

            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onSelectSource)
                        .padding(vertical = 6.dp)
                ) {
                    RadioButton(
                        selected = userPreferences.colorSource == colorSource,
                        onClick = onSelectSource
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        val colorSourceName = when (colorSource) {
                            ColorSource.SYSTEM -> stringResource(id = R.string.color_source_system)
                            ColorSource.PREDEFINED -> stringResource(id = R.string.color_source_predefined)
                            ColorSource.CUSTOM -> stringResource(id = R.string.color_source_custom)
                        }
                        Text(text = colorSourceName)
                        if (colorSource == ColorSource.SYSTEM) {
                            Text(
                                text = stringResource(id = R.string.color_source_system_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (userPreferences.colorSource == colorSource) {
                    when (colorSource) {
                        ColorSource.PREDEFINED -> {
                            val currentThemeName =
                                userPreferences.predefinedColorName ?: predefinedThemeList.first().id

                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 44.dp, top = 4.dp, bottom = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                predefinedThemeList.forEach { palette ->
                                    val preview = if (isDark) palette.dark else palette.light
                                    val selected = currentThemeName == palette.id
                                    Surface(
                                        onClick = { onPredefinedColorSelected(palette.id) },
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
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(22.dp)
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
                                                        modifier = Modifier.size(14.dp)
                                                    )
                                                }
                                            }
                                            Text(
                                                text = paletteDisplayName(palette.id),
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                color = if (selected) {
                                                    MaterialTheme.colorScheme.onPrimaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                },
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        ColorSource.CUSTOM -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 44.dp, top = 4.dp, bottom = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                    itemVerticalAlignment = Alignment.CenterVertically
                                ) {
                                    quickCustomSwatches.forEach { swatch ->
                                        val isSelected = activeCustomColor.toArgb() == swatch.toArgb()
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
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
                                                .clickable { saveCustomSeed(swatch) },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (isSelected) {
                                                Icon(
                                                    imageVector = Icons.Default.Check,
                                                    contentDescription = null,
                                                    tint = Color.White,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                    }

                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(activeCustomColor)
                                            .border(
                                                width = 1.5.dp,
                                                color = MaterialTheme.colorScheme.outline,
                                                shape = CircleShape
                                            )
                                            .clickable { showDialog = true },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Colorize,
                                            contentDescription = stringResource(id = R.string.settings_color_pick_custom),
                                            tint = if (activeCustomColor.luminance() > 0.5f) Color.Black else Color.White,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }

                        else -> {}
                    }
                }
            }
        }
    }
}

@Composable
fun ColorPickerButton(label: String, colorValue: Int?, fallbackColor: Color, onClick: () -> Unit) {
    val color = colorValue?.let { Color(it) } ?: fallbackColor
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(color)
                .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                .clickable(onClick = onClick)
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun ColorPickerDialog(
    initialColor: Color,
    onDismiss: () -> Unit,
    onColorSelected: (Color) -> Unit
) {
    val controller = rememberColorPickerController()
    Dialog(onDismissRequest = onDismiss) {
        Card {
            Column(modifier = Modifier.padding(16.dp)) {
                HsvColorPicker(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(300.dp)
                        .padding(10.dp),
                    controller = controller,
                    initialColor = initialColor
                )
                Spacer(modifier = Modifier.height(16.dp))
                BrightnessSlider(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp)
                        .height(35.dp),
                    controller = controller
                )
                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(id = R.string.cancel))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(onClick = { onColorSelected(controller.selectedColor.value) }) {
                        Text(stringResource(id = R.string.ok))
                    }
                }
            }
        }
    }
}

@Composable
private fun LanguageSettings(
    currentLanguage: String,
    availableLanguages: List<Language>,
    onLanguageSelected: (String) -> Unit
) {
    var showDialog by remember { mutableStateOf(false) }

    if (showDialog) {
        LanguageSelectionDialog(
            currentLanguage = currentLanguage,
            availableLanguages = availableLanguages,
            onLanguageSelected = {
                onLanguageSelected(it)
                showDialog = false
            },
            onDismiss = { showDialog = false }
        )
    }

    Column {
        SectionTitle(stringResource(id = R.string.settings_language_title))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showDialog = true }
                .padding(vertical = 8.dp)
        ) {
            Text(
                stringResource(id = R.string.settings_language_label),
                modifier = Modifier.weight(1f)
            )
            val currentLanguageName = availableLanguages.find { it.code == currentLanguage }
                ?.let { stringResource(id = it.displayLanguage) }
                ?: currentLanguage // Fallback to the language code if its name isn't found
            Text(text = currentLanguageName)
        }
    }
}

@Composable
private fun LanguageSelectionDialog(
    currentLanguage: String,
    availableLanguages: List<Language>,
    onLanguageSelected: (String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(stringResource(id = R.string.settings_language_dialog_title)) },
        text = {
            LazyColumn {
                items(availableLanguages) { language ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onLanguageSelected(language.code) }
                            .padding(vertical = 12.dp)
                    ) {
                        RadioButton(
                            selected = currentLanguage == language.code,
                            onClick = { onLanguageSelected(language.code) }
                        )
                        Spacer(modifier = Modifier.width(16.dp))
                        Text(stringResource(id = language.displayLanguage))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(id = R.string.cancel))
            }
        }
    )
}

@Composable
private fun TelemetrySettings(
    telemetryEnabled: Boolean,
    telemetryInfo: TelemetryInfo?,
    onTelemetryEnabledChange: (Boolean) -> Unit
) {
    Column {
        SectionTitle(stringResource(id = R.string.settings_telemetry_title))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onTelemetryEnabledChange(!telemetryEnabled) }
                .padding(vertical = 8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = stringResource(id = R.string.settings_telemetry_label))
                
                val statusText = when {
                    telemetryInfo == null -> stringResource(id = R.string.settings_telemetry_status_not_configured)
                    telemetryInfo.healthy -> stringResource(id = R.string.settings_telemetry_status_active)
                    else -> stringResource(id = R.string.settings_telemetry_status_unavailable)
                }
                
                val statusColor = when {
                    telemetryInfo?.healthy == true -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.error
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(id = R.string.settings_telemetry_status_label),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = statusColor,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Switch(
                checked = telemetryEnabled,
                onCheckedChange = onTelemetryEnabledChange
            )
        }
    }
}

@Composable
private fun ServerSettings(viewModel: SettingsViewModel) {
    val backendUrl by viewModel.backendUrl.collectAsStateWithLifecycle(initialValue = "")
    val validationState by viewModel.validationState.collectAsStateWithLifecycle()
    val settingsState by viewModel.settingState.collectAsStateWithLifecycle()
    var currentBackendUrl by remember(backendUrl) { mutableStateOf(backendUrl) }
    val requestLocalNetworkThenValidate = org.friesoft.porturl.ui.utils.rememberLocalNetworkPermissionRequester {
        viewModel.saveAndValidateBackendUrl(currentBackendUrl.trim())
    }

    Column {
        SectionTitle(stringResource(id = R.string.settings_server_title))
        OutlinedTextField(
            value = currentBackendUrl,
            onValueChange = { currentBackendUrl = it },
            label = { Text(stringResource(id = R.string.settings_server_backend_url_label)) },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(stringResource(id = R.string.settings_server_backend_url_placeholder)) },
            isError = validationState == ValidationState.ERROR,
            enabled = validationState != ValidationState.LOADING,
            singleLine = true
        )
        
        settingsState.backendVersion?.let { version ->
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(id = R.string.settings_backend_version, version),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(id = R.string.settings_server_backend_url_hint),
            style = MaterialTheme.typography.bodySmall
        )
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = { requestLocalNetworkThenValidate() },
            modifier = Modifier.fillMaxWidth(),
            enabled = validationState != ValidationState.LOADING
        ) {
            if (validationState == ValidationState.LOADING) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    color = MaterialTheme.colorScheme.onPrimary
                )
            } else {
                Text(stringResource(id = R.string.settings_server_save_and_validate_button))
            }
        }
    }
}

@Composable
private fun AdminOperations(
    onExportClick: () -> Unit,
    onImportClick: () -> Unit
) {
    Column {
        SectionTitle(stringResource(id = R.string.settings_admin_title))
        Button(
            onClick = onExportClick,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(id = R.string.settings_admin_export_button))
        }
        Spacer(modifier = Modifier.height(8.dp))
        Button(
            onClick = onImportClick,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
        ) {
            Text(stringResource(id = R.string.settings_admin_import_button), color = MaterialTheme.colorScheme.onError)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VpnSettings(
    vpnConfig: VpnConfig,
    vpnEnvironment: VpnEnvironmentStatus,
    backendStatus: org.friesoft.porturl.data.network.BackendStatus,
    onSaveVpnConfig: (VpnConfig) -> Unit,
    onTestConnect: (VpnConfig) -> Unit,
    onTestDisconnect: (VpnConfig) -> Unit,
    onRefreshEnvironment: () -> Unit,
    onOpenVpnApp: (VpnProvider) -> Unit,
    onOpenVpnAppAndConnect: (VpnProvider, VpnConfig) -> Unit,
    onOpenVpnAppSettings: (VpnProvider) -> Unit,
    onOpenAppSettings: () -> Unit
) {
    var provider by remember(vpnConfig) { mutableStateOf(vpnConfig.provider) }
    var tunnelName by remember(vpnConfig) { mutableStateOf(vpnConfig.tunnelName) }
    var wgTunnelKey by remember(vpnConfig) { mutableStateOf(vpnConfig.wgTunnelKey) }
    var autoConnect by remember(vpnConfig) { mutableStateOf(vpnConfig.autoConnect) }
    var showKey by remember { mutableStateOf(false) }

    val draftConfig = remember(provider, tunnelName, wgTunnelKey, autoConnect) {
        VpnConfig(
            provider = provider,
            tunnelName = tunnelName,
            wgTunnelKey = wgTunnelKey,
            autoConnect = autoConnect
        ).normalized()
    }
    val hasChanges = draftConfig != vpnConfig.normalized()

    val wireGuardPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        onRefreshEnvironment()
    }

    Column {
        SectionTitle(stringResource(id = R.string.settings_vpn_title))
        Text(
            text = stringResource(id = R.string.settings_vpn_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))

        // Provider: Disabled
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable {
                    provider = VpnProvider.NONE
                    if (vpnConfig.provider != VpnProvider.NONE) {
                        onSaveVpnConfig(draftConfig.copy(provider = VpnProvider.NONE))
                    }
                }
                .padding(vertical = 4.dp)
        ) {
            RadioButton(
                selected = provider == VpnProvider.NONE,
                onClick = {
                    provider = VpnProvider.NONE
                    if (vpnConfig.provider != VpnProvider.NONE) {
                        onSaveVpnConfig(draftConfig.copy(provider = VpnProvider.NONE))
                    }
                }
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(text = stringResource(id = R.string.settings_vpn_provider_none))
        }

        // Provider: Official WireGuard
        VpnProviderOptionRow(
            label = stringResource(id = R.string.settings_vpn_provider_wireguard),
            selected = provider == VpnProvider.WIREGUARD,
            isInstalled = vpnEnvironment.isWireGuardInstalled,
            onSelect = { provider = VpnProvider.WIREGUARD }
        )

        if (provider == VpnProvider.WIREGUARD) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, top = 6.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = tunnelName,
                    onValueChange = { tunnelName = it },
                    label = { Text(stringResource(id = R.string.settings_vpn_tunnel_name_label)) },
                    placeholder = { Text(stringResource(id = R.string.settings_vpn_tunnel_name_placeholder)) },
                    supportingText = { Text(stringResource(id = R.string.settings_vpn_tunnel_name_hint_wireguard)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                // WireGuard permission & battery optimization status
                val wireGuardNeedsAttention = !vpnEnvironment.isWireGuardPermissionGranted ||
                    vpnEnvironment.isWireGuardBatteryUnrestricted == false
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (wireGuardNeedsAttention) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(
                                id = if (vpnEnvironment.isWireGuardPermissionGranted) {
                                    R.string.settings_vpn_wireguard_permission_granted
                                } else {
                                    R.string.settings_vpn_wireguard_permission_missing
                                }
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium
                        )
                        if (!vpnEnvironment.isWireGuardPermissionGranted) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (vpnEnvironment.isWireGuardPermissionDefined) {
                                    TextButton(
                                        onClick = {
                                            wireGuardPermissionLauncher.launch(
                                                VpnController.WIREGUARD_PERMISSION_CONTROL_TUNNELS
                                            )
                                        }
                                    ) {
                                        Text(stringResource(id = R.string.settings_vpn_wireguard_permission_button))
                                    }
                                }
                                TextButton(onClick = onOpenAppSettings) {
                                    Text(stringResource(id = R.string.settings_vpn_open_app_settings))
                                }
                            }
                        }
                        if (vpnEnvironment.isWireGuardInstalled) {
                            when (vpnEnvironment.isWireGuardBatteryUnrestricted) {
                                true -> Text(
                                    text = stringResource(id = R.string.settings_vpn_wireguard_battery_unrestricted),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium
                                )
                                false -> Text(
                                    text = stringResource(id = R.string.settings_vpn_wireguard_battery_restricted),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium
                                )
                                null -> Unit
                            }
                        }
                        Text(
                            text = stringResource(id = R.string.settings_vpn_wireguard_remote_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (vpnEnvironment.isWireGuardInstalled) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (vpnEnvironment.isWireGuardBatteryUnrestricted != true) {
                                    TextButton(onClick = { onOpenVpnAppSettings(VpnProvider.WIREGUARD) }) {
                                        Text(stringResource(id = R.string.settings_vpn_battery_settings_button))
                                    }
                                }
                                TextButton(onClick = { onOpenVpnApp(VpnProvider.WIREGUARD) }) {
                                    Text(stringResource(id = R.string.settings_vpn_open_wireguard))
                                }
                            }
                        }
                    }
                }
            }
        }

        // Provider: WG Tunnel
        VpnProviderOptionRow(
            label = stringResource(id = R.string.settings_vpn_provider_wg_tunnel),
            selected = provider == VpnProvider.WG_TUNNEL,
            isInstalled = vpnEnvironment.isWgTunnelInstalled,
            onSelect = { provider = VpnProvider.WG_TUNNEL }
        )

        if (provider == VpnProvider.WG_TUNNEL) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, top = 6.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = tunnelName,
                    onValueChange = { tunnelName = it },
                    label = { Text(stringResource(id = R.string.settings_vpn_tunnel_name_optional_label)) },
                    placeholder = { Text(stringResource(id = R.string.settings_vpn_tunnel_name_placeholder)) },
                    supportingText = { Text(stringResource(id = R.string.settings_vpn_tunnel_name_hint_wg_tunnel)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = wgTunnelKey,
                    onValueChange = { wgTunnelKey = it },
                    label = { Text(stringResource(id = R.string.settings_vpn_wg_tunnel_key_label)) },
                    supportingText = { Text(stringResource(id = R.string.settings_vpn_wg_tunnel_key_hint)) },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                imageVector = if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = stringResource(id = R.string.settings_vpn_toggle_key_visibility)
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                val wgTunnelBatteryRestricted = vpnEnvironment.isWgTunnelInstalled &&
                    vpnEnvironment.isWgTunnelBatteryUnrestricted == false
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (wgTunnelBatteryRestricted) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(id = R.string.settings_vpn_wg_tunnel_remote_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (wgTunnelBatteryRestricted) {
                                MaterialTheme.colorScheme.onTertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            }
                        )
                        if (wgTunnelBatteryRestricted) {
                            Text(
                                text = stringResource(id = R.string.settings_vpn_wg_tunnel_battery_restricted),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                        if (vpnEnvironment.isWgTunnelInstalled) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (wgTunnelBatteryRestricted) {
                                    TextButton(onClick = { onOpenVpnAppSettings(VpnProvider.WG_TUNNEL) }) {
                                        Text(stringResource(id = R.string.settings_vpn_battery_settings_button))
                                    }
                                }
                                TextButton(onClick = { onOpenVpnApp(VpnProvider.WG_TUNNEL) }) {
                                    Text(stringResource(id = R.string.settings_vpn_open_wg_tunnel))
                                }
                            }
                        }
                    }
                }
            }
        }

        if (provider != VpnProvider.NONE) {
            Spacer(modifier = Modifier.height(4.dp))
            val onAutoConnectToggle: (Boolean) -> Unit = { enabled ->
                autoConnect = enabled
                val updated = draftConfig.copy(autoConnect = enabled)
                if (updated.isConfigured) {
                    onSaveVpnConfig(updated)
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onAutoConnectToggle(!autoConnect) }
                    .padding(vertical = 8.dp)
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(text = stringResource(id = R.string.settings_vpn_auto_connect_label))
                    Text(
                        text = stringResource(id = R.string.settings_vpn_auto_connect_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = autoConnect,
                    onCheckedChange = onAutoConnectToggle
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = { onSaveVpnConfig(draftConfig) },
                modifier = Modifier.fillMaxWidth(),
                enabled = hasChanges
            ) {
                Text(stringResource(id = R.string.settings_vpn_save_button))
            }

            Spacer(modifier = Modifier.height(8.dp))
            val isActivatingVpn = backendStatus.state == org.friesoft.porturl.data.network.ReachabilityState.ACTIVATING_VPN
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { onTestConnect(draftConfig) },
                    enabled = draftConfig.isConfigured && !isActivatingVpn,
                    modifier = Modifier.weight(1f)
                ) {
                    if (isActivatingVpn) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = stringResource(id = R.string.settings_vpn_test_connect),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = { onTestDisconnect(draftConfig) },
                    enabled = draftConfig.isConfigured && !isActivatingVpn,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = stringResource(id = R.string.settings_vpn_test_disconnect),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            val didNotConnect = backendStatus.vpnMessage as? org.friesoft.porturl.data.network.VpnStatusMessage.VpnDidNotConnect
            if (didNotConnect != null && didNotConnect.provider == provider) {
                Spacer(modifier = Modifier.height(8.dp))
                val providerName = stringResource(
                    id = if (provider == VpnProvider.WIREGUARD) {
                        R.string.settings_vpn_provider_wireguard
                    } else {
                        R.string.settings_vpn_provider_wg_tunnel
                    }
                )
                val statusText = when {
                    didNotConnect.vpnInterfaceActive -> stringResource(
                        R.string.backend_status_vpn_active_but_unreachable,
                        providerName
                    )
                    didNotConnect.isBatteryOptimized || vpnEnvironment.isBatteryOptimized(provider) -> stringResource(
                        R.string.backend_status_vpn_battery_restricted,
                        providerName
                    )
                    else -> stringResource(
                        R.string.backend_status_vpn_did_not_connect,
                        providerName
                    )
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (!didNotConnect.vpnInterfaceActive) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { onOpenVpnAppAndConnect(provider, draftConfig) }) {
                                    Text(
                                        stringResource(
                                            id = if (provider == VpnProvider.WIREGUARD) {
                                                R.string.settings_vpn_open_wireguard_and_connect
                                            } else {
                                                R.string.settings_vpn_open_wg_tunnel_and_connect
                                            }
                                        )
                                    )
                                }
                                TextButton(onClick = { onOpenVpnAppSettings(provider) }) {
                                    Text(stringResource(id = R.string.settings_vpn_battery_settings_button))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VpnProviderOptionRow(
    label: String,
    selected: Boolean,
    isInstalled: Boolean,
    onSelect: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onSelect)
            .padding(vertical = 4.dp)
    ) {
        RadioButton(
            selected = selected,
            onClick = onSelect
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            modifier = Modifier.weight(1f)
        )
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = if (isInstalled) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHighest
            }
        ) {
            Text(
                text = stringResource(
                    id = if (isInstalled) {
                        R.string.settings_vpn_app_installed
                    } else {
                        R.string.settings_vpn_app_not_installed
                    }
                ),
                style = MaterialTheme.typography.labelSmall,
                color = if (isInstalled) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
    }
}

@Composable
private fun DemoModeSettings(
    onResetDemoData: () -> Unit,
    onExitDemoMode: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle(stringResource(id = R.string.settings_demo_title))
        Text(
            text = stringResource(id = R.string.settings_demo_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedButton(
            onClick = onResetDemoData,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(id = R.string.demo_reset_data_button))
        }
        Button(
            onClick = onExitDemoMode,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError
            )
        ) {
            Text(stringResource(id = R.string.demo_exit_mode_button))
        }
    }
}

@Composable
private fun DemoDisabledServerSettings(onExitDemoMode: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle(stringResource(id = R.string.settings_server_title))
        Text(
            text = stringResource(id = R.string.settings_demo_server_disabled),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedButton(
            onClick = onExitDemoMode,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(id = R.string.settings_demo_connect_real_server))
        }
    }
}

@Composable
private fun DemoDisabledVpnSettings() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(id = R.string.settings_vpn_title))
        Text(
            text = stringResource(id = R.string.settings_demo_vpn_disabled),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun DemoDisabledTelemetrySettings() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(id = R.string.settings_telemetry_title))
        Text(
            text = stringResource(id = R.string.settings_demo_telemetry_disabled),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}


