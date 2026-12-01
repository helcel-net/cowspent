package net.helcel.cowspent.android.settings

import android.graphics.Color
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.AlertDialog
import androidx.compose.material.Icon
import androidx.compose.material.IconButton
import androidx.compose.material.MaterialTheme
import androidx.compose.material.RadioButton
import androidx.compose.material.Scaffold
import androidx.compose.material.Slider
import androidx.compose.material.Checkbox
import androidx.compose.material.Switch
import androidx.compose.material.SwitchDefaults
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.material.TopAppBar
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Brightness2
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import net.helcel.cowspent.R
import net.helcel.cowspent.android.helper.ColorPicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.helcel.cowspent.model.DBAccountProject
import net.helcel.cowspent.persistence.CowspentSQLiteOpenHelper
import net.helcel.cowspent.persistence.CowspentServerSyncHelper
import net.helcel.cowspent.util.ColorUtils
import net.helcel.cowspent.util.Cowspent
import net.helcel.cowspent.util.SyncSettings

@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onAccountSettingsClick: () -> Unit,
    onAboutClick: () -> Unit,
    onColorSelected: (Int) -> Unit,
    onNightModeChanged: (String) -> Unit = {},
    onRestoreDeletedProjects: (List<DBAccountProject>) -> Unit = {}
) {
    val context = LocalContext.current
    val sharedPreferences = remember { PreferenceManager.getDefaultSharedPreferences(context) }

    val keyNightMode = stringResource(R.string.pref_key_night_mode)
    val valNightModeSystem = stringResource(R.string.pref_value_night_mode_system)
    val valNightModeNo = stringResource(R.string.pref_value_night_mode_no)
    val valNightModeYes = stringResource(R.string.pref_value_night_mode_yes)

    val keyColorMode = stringResource(R.string.pref_key_color_mode)
    val keyUseServerColor = stringResource(R.string.pref_key_use_server_color)
    val keyUseSystemColor = stringResource(R.string.pref_key_use_system_color)
    val keyColor = stringResource(R.string.pref_key_color)
    val keyOfflineMode = stringResource(R.string.pref_key_offline_mode)
    val keyShowArchived = stringResource(R.string.pref_key_show_archived)
    val keyExtraFeatures = stringResource(R.string.pref_key_extra_features)
    val keyStatsIncludeDeactivated = stringResource(R.string.pref_key_stats_include_deactivated)
    val keyAutoCategorize = stringResource(R.string.pref_key_auto_categorize)
    val keyFullSyncDelay = stringResource(R.string.pref_key_full_sync_delay)
    val keyLastAccountSync = stringResource(R.string.pref_key_last_account_sync_timestamp)
    val keyBillFieldOrder = stringResource(R.string.pref_key_bill_field_order)
    val billAmountFirstValue = stringResource(R.string.pref_value_bill_amount_first)
    val billWhatFirstValue = stringResource(R.string.pref_value_bill_what_first)

    val isNextcloudConfigured = CowspentServerSyncHelper.isNextcloudAccountConfigured(context)

    var deletedProjects by remember { mutableStateOf(emptyList<DBAccountProject>()) }
    var showRestoreDialog by remember { mutableStateOf(false) }

    // Off the main thread: this reads the account projects table.
    LaunchedEffect(Unit) {
        deletedProjects = withContext(Dispatchers.IO) {
            CowspentSQLiteOpenHelper.getInstance(context).cowspentServerSyncHelper.deletedAccountProjects()
        }
    }

    // States for preferences
    var nightMode by remember(keyNightMode) {
        mutableStateOf(sharedPreferences.getString(keyNightMode, "-1") ?: "-1")
    }

    var colorMode by remember(keyColorMode, keyUseServerColor, keyUseSystemColor, isNextcloudConfigured) {
        val savedMode = sharedPreferences.getString(keyColorMode, null)
        val mode = savedMode ?: run {
            val useServer = sharedPreferences.getBoolean(keyUseServerColor, false)
            val useSystem = sharedPreferences.getBoolean(keyUseSystemColor, true)
            when {
                useServer && isNextcloudConfigured -> "server"
                useSystem -> "system"
                else -> "manual"
            }
        }
        // Fallback to system if server is selected but not configured
        mutableStateOf(if (mode == "server" && !isNextcloudConfigured) "system" else mode)
    }

    // Apply theme globally only when leaving settings to avoid flickering/restarts during selection
    DisposableEffect(nightMode) {
        onDispose {
            Cowspent.setAppTheme(nightMode.toInt())
        }
    }

    var appColor by remember(keyColor) {
        mutableIntStateOf(sharedPreferences.getInt(keyColor, Color.BLUE))
    }
    var offlineMode by remember(keyOfflineMode) {
        mutableStateOf(sharedPreferences.getBoolean(keyOfflineMode, false))
    }
    var showArchived by remember(keyShowArchived) {
        mutableStateOf(sharedPreferences.getBoolean(keyShowArchived, false))
    }
    var extraFeatures by remember(keyExtraFeatures) {
        mutableStateOf(sharedPreferences.getBoolean(keyExtraFeatures, false))
    }
    var statsIncludeDeactivated by remember(keyStatsIncludeDeactivated) {
        mutableStateOf(sharedPreferences.getBoolean(keyStatsIncludeDeactivated, false))
    }
    var autoCategorize by remember(keyAutoCategorize) {
        mutableStateOf(sharedPreferences.getBoolean(keyAutoCategorize, false))
    }
    var billFieldOrder by remember(keyBillFieldOrder) {
        mutableStateOf(sharedPreferences.getString(keyBillFieldOrder, billAmountFirstValue) ?: billAmountFirstValue)
    }
    
    val fullSyncDelays = SyncSettings.FULL_SYNC_DELAY_CHOICES_MINUTES
    val fullSyncDelayLabels = listOf(
        stringResource(R.string.pref_value_sync_always),
        stringResource(R.string.pref_value_sync_1h),
        stringResource(R.string.pref_value_sync_1d),
        stringResource(R.string.pref_value_sync_1w)
    )

    var fullSyncDelay by remember(keyFullSyncDelay) {
        mutableIntStateOf(SyncSettings.fullSyncDelayMinutes(context))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.action_settings)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                backgroundColor = MaterialTheme.colors.primary,
                elevation = 0.dp
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
        ) {
            // Appearance
            SettingsCategory(stringResource(R.string.settings_appearance))

            SettingsListPreference(
                title = stringResource(R.string.settings_night_mode),
                icon = Icons.Default.Brightness2,
                value = nightMode,
                entries = mapOf(
                    valNightModeSystem to stringResource(R.string.pref_value_theme_system),
                    valNightModeNo to stringResource(R.string.pref_value_theme_light),
                    valNightModeYes to stringResource(R.string.pref_value_theme_dark)
                ),
                onValueChange = {
                    nightMode = it
                    sharedPreferences.edit {
                        putString(keyNightMode, it)
                    }
                    onNightModeChanged(it)
                }
            )

            val colorModeEntries = buildMap {
                put("system", stringResource(R.string.pref_value_color_system))
                if (isNextcloudConfigured) {
                    put("server", stringResource(R.string.pref_value_color_server))
                }
                put("manual", stringResource(R.string.pref_value_color_manual))
            }

            SettingsListPreference(
                title = stringResource(R.string.settings_color_mode),
                icon = Icons.Default.Palette,
                value = colorMode,
                entries = colorModeEntries,
                onValueChange = { mode ->
                    colorMode = mode
                    sharedPreferences.edit {
                        putString(keyColorMode, mode)
                        // Keep legacy flags in sync just in case
                        putBoolean(keyUseServerColor, mode == "server")
                        putBoolean(keyUseSystemColor, mode == "system")
                    }
                    if (mode == "server") {
                        CowspentSQLiteOpenHelper.getInstance(context).cowspentServerSyncHelper.runAccountProjectsSync()
                    }
                    onColorSelected(ColorUtils.primaryColor(context))
                }
            )

            if (colorMode == "manual") {
                SettingsColorPreference(
                    title = stringResource(R.string.settings_color_custom),
                    summary = stringResource(R.string.settings_color_custom),
                    icon = Icons.Default.Palette,
                    initialColor = appColor,
                    onColorSelected = {
                        appColor = it
                        sharedPreferences.edit {
                            putInt(keyColor, it)
                        }
                        onColorSelected(it)
                    }
                )
            }

            // Network
            SettingsCategory(stringResource(R.string.settings_network))

            SettingsSwitchPreference(
                title = stringResource(R.string.settings_offline_mode),
                summary = stringResource(R.string.settings_offline_mode_summary),
                icon = Icons.Default.Sync,
                checked = offlineMode,
                onCheckedChange = {
                    offlineMode = it
                    sharedPreferences.edit {
                        putBoolean(keyOfflineMode, it)
                    }
                }
            )

            SettingsPreference(
                title = stringResource(R.string.title_account),
                icon = Icons.Default.AccountCircle,
                onClick = onAccountSettingsClick
            )

            // Nothing held back means nothing to undo, so the row is not offered at all.
            if (deletedProjects.isNotEmpty()) {
                SettingsPreference(
                    title = stringResource(R.string.settings_restore_deleted_projects),
                    summary = pluralStringResource(
                        R.plurals.settings_restore_deleted_projects_summary,
                        deletedProjects.size,
                        deletedProjects.size
                    ),
                    icon = Icons.Default.Restore,
                    onClick = { showRestoreDialog = true }
                )
            }

            if (showRestoreDialog) {
                RestoreDeletedProjectsDialog(
                    projects = deletedProjects,
                    onDismiss = { showRestoreDialog = false },
                    onConfirm = { chosen ->
                        showRestoreDialog = false
                        onRestoreDeletedProjects(chosen)
                        deletedProjects = deletedProjects - chosen.toSet()
                    }
                )
            }

            // Other
            SettingsCategory(stringResource(R.string.settings_other))

            SettingsSwitchPreference(
                title = stringResource(R.string.settings_extra_features),
                summary = stringResource(R.string.settings_extra_features_summary),
                icon = Icons.Default.Info,
                checked = extraFeatures,
                onCheckedChange = {
                    extraFeatures = it
                    sharedPreferences.edit {
                        putBoolean(keyExtraFeatures, it)
                    }
                }
            )

            if (extraFeatures) {
                SettingsListPreference(
                    title = stringResource(R.string.settings_bill_field_order),
                    icon = Icons.Default.SwapVert,
                    value = billFieldOrder,
                    entries = mapOf(
                        billAmountFirstValue to stringResource(R.string.settings_bill_amount_first),
                        billWhatFirstValue to stringResource(R.string.settings_bill_what_first)
                    ),
                    onValueChange = { value ->
                        billFieldOrder = value
                        sharedPreferences.edit { putString(keyBillFieldOrder, value) }
                    }
                )

                SettingsSwitchPreference(
                    title = stringResource(R.string.settings_show_archived),
                    icon = Icons.Default.Archive,
                    checked = showArchived,
                    onCheckedChange = {
                        showArchived = it
                        sharedPreferences.edit {
                            putBoolean(keyShowArchived, it)
                            if (!it) {
                                val selectedProjectId = sharedPreferences.getLong("selected_project", 0)
                                if (selectedProjectId != 0L) {
                                    val db = CowspentSQLiteOpenHelper.getInstance(context)
                                    val project = db.getProject(selectedProjectId)
                                    if (project?.isArchived == true) {
                                        putLong("selected_project", 0)
                                    }
                                }
                            }
                        }
                    }
                )

                SettingsSwitchPreference(
                    title = stringResource(R.string.settings_stats_include_deactivated),
                    icon = Icons.Default.Group,
                    checked = statsIncludeDeactivated,
                    onCheckedChange = {
                        statsIncludeDeactivated = it
                        sharedPreferences.edit {
                            putBoolean(keyStatsIncludeDeactivated, it)
                        }
                    }
                )

                SettingsSwitchPreference(
                    title = stringResource(R.string.settings_auto_categorize),
                    summary = stringResource(R.string.settings_auto_categorize_summary),
                    icon = Icons.Default.Category,
                    checked = autoCategorize,
                    onCheckedChange = {
                        autoCategorize = it
                        sharedPreferences.edit {
                            putBoolean(keyAutoCategorize, it)
                        }
                    }
                )

                SettingsSliderPreference(
                    title = stringResource(R.string.settings_full_sync_delay),
                    summary = stringResource(R.string.settings_full_sync_delay_summary),
                    icon = Icons.Default.Sync,
                    value = fullSyncDelay,
                    values = fullSyncDelays,
                    labels = fullSyncDelayLabels,
                    onValueChange = { newDelay ->
                        // Slider reports every drag delta, not just the snapped steps.
                        if (newDelay != fullSyncDelay) {
                            fullSyncDelay = newDelay
                            sharedPreferences.edit {
                                putInt(keyFullSyncDelay, newDelay)
                            }
                        }
                    }
                )
            }

            SettingsPreference(
                title = stringResource(R.string.title_about),
                icon = Icons.Default.Info,
                onClick = onAboutClick
            )
        }
    }
}

@Composable
fun RestoreDeletedProjectsDialog(
    projects: List<DBAccountProject>,
    onDismiss: () -> Unit,
    onConfirm: (List<DBAccountProject>) -> Unit
) {
    val selected = remember(projects) { mutableStateListOf<DBAccountProject>().apply { addAll(projects) } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_restore_deleted_projects)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                projects.forEach { project ->
                    val isSelected = project in selected
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = isSelected,
                                onClick = {
                                    if (isSelected) selected.remove(project) else selected.add(project)
                                }
                            )
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = isSelected, onCheckedChange = null)
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text(
                                text = project.name.ifEmpty { project.remoteId },
                                style = MaterialTheme.typography.subtitle1
                            )
                            Text(text = project.ncUrl, style = MaterialTheme.typography.caption)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(selected.toList()) },
                enabled = selected.isNotEmpty()
            ) {
                Text(stringResource(R.string.settings_restore_deleted_projects_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.simple_cancel)) }
        }
    )
}

@Composable
fun SettingsCategory(title: String) {
    Text(
        text = title.uppercase(),
        modifier = Modifier.padding(start = 16.dp, top = 24.dp, bottom = 8.dp),
        color = MaterialTheme.colors.onSurface,
        style = MaterialTheme.typography.subtitle1,
        fontWeight = FontWeight.Bold
    )
}

@Composable
fun SettingsPreference(
    title: String,
    summary: String? = null,
    icon: Any? = null,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(16.dp, 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SettingsIcon(icon)
        Spacer(modifier = Modifier.width(32.dp))
        Column {
            Text(text = title, style = MaterialTheme.typography.subtitle1)
            if (summary != null) {
                Text(text = summary, style = MaterialTheme.typography.caption)
            }
        }
    }
}

@Composable
fun SettingsSwitchPreference(
    title: String,
    summary: String? = null,
    icon: Any? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(16.dp, 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SettingsIcon(icon)
        Spacer(modifier = Modifier.width(32.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.subtitle1)
            if (summary != null) {
                Text(text = summary, style = MaterialTheme.typography.caption)
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                uncheckedThumbColor = MaterialTheme.colors.onSurface
            )
        )
    }
}

@Composable
fun SettingsListPreference(
    title: String,
    icon: Any? = null,
    value: String,
    entries: Map<String, String>,
    onValueChange: (String) -> Unit
) {
    var showDialog by remember { mutableStateOf(false) }

    SettingsPreference(
        title = title,
        summary = entries[value],
        icon = icon,
        onClick = { showDialog = true }
    )

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(title) },
            text = {
                Column {
                    entries.forEach { (key, label) ->
                        Row(
                            Modifier.fillMaxWidth()
                                .selectable(
                                    selected = (key == value),
                                    onClick = {
                                        onValueChange(key)
                                        showDialog = false
                                    }
                                ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = (key == value), onClick = null)
                            Spacer(Modifier.width(8.dp))
                            Text(text = label)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text(stringResource(R.string.simple_cancel))
                }
            }
        )
    }
}

@Composable
fun SettingsColorPreference(
    title: String,
    summary: String? = null,
    icon: Any? = null,
    initialColor: Int,
    onColorSelected: (Int) -> Unit
) {
    var showDialog by remember { mutableStateOf(false) }
    var tempColor by remember { mutableIntStateOf(initialColor) }

    SettingsPreference(
        title = title,
        summary = summary,
        icon = icon,
        onClick = {
            tempColor = initialColor
            showDialog = true
        }
    )

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(title) },
            text = {
                ColorPicker(initialColor = tempColor) {
                    tempColor = it
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onColorSelected(tempColor)
                    showDialog = false
                }) {
                    Text(stringResource(R.string.simple_ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text(stringResource(R.string.simple_cancel))
                }
            }
        )
    }
}

@Composable
fun SettingsSliderPreference(
    title: String,
    summary: String? = null,
    icon: Any? = null,
    value: Int,
    values: List<Int>,
    labels: List<String>,
    onValueChange: (Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SettingsIcon(icon)
            Spacer(modifier = Modifier.width(32.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.subtitle1)
                if (summary != null) {
                    Text(text = summary, style = MaterialTheme.typography.caption)
                }
            }
        }
        
        val currentIndex = values.indexOf(value).coerceAtLeast(0)
        val steps = (values.size - 2).coerceAtLeast(0)
        
        Column(modifier = Modifier.padding(start = 56.dp, top = 8.dp)) {
            Slider(
                value = currentIndex.toFloat(),
                onValueChange = { onValueChange(values[it.roundToInt()]) },
                valueRange = 0f..(values.size - 1).toFloat(),
                steps = steps
            )
            Text(text = labels[currentIndex], style = MaterialTheme.typography.caption, fontWeight = FontWeight.Bold, color = MaterialTheme.colors.primary)
        }
    }
}

@Composable
fun SettingsIcon(icon: Any?) {
    Box(modifier = Modifier.size(24.dp), contentAlignment = Alignment.Center) {
        when (icon) {
            is ImageVector -> Icon(icon, contentDescription = null, tint = MaterialTheme.colors.onSurface.copy(alpha = 0.6f))
            is Painter -> Icon(icon, contentDescription = null, tint = MaterialTheme.colors.onSurface.copy(alpha = 0.6f))
        }
    }
}

@Preview(showBackground = true)
@Composable
fun SettingsScreenPreview() {
    MaterialTheme {
        SettingsScreen(
            onBack = {},
            onAccountSettingsClick = {},
            onAboutClick = {},
            onColorSelected = {},
            onNightModeChanged = {}
        )
    }
}
