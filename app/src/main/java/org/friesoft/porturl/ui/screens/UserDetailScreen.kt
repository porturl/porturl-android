package org.friesoft.porturl.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LockReset
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.friesoft.porturl.R
import org.friesoft.porturl.client.model.Application
import org.friesoft.porturl.client.model.User
import org.friesoft.porturl.ui.components.PortUrlTopAppBar
import org.friesoft.porturl.ui.components.UserAvatar
import org.friesoft.porturl.ui.components.displayName
import org.friesoft.porturl.ui.components.fullName
import org.friesoft.porturl.ui.navigation.Navigator
import org.friesoft.porturl.ui.utils.isValidEmail
import org.friesoft.porturl.viewmodels.AuthViewModel
import org.friesoft.porturl.viewmodels.SettingsViewModel
import org.friesoft.porturl.viewmodels.UserDetailViewModel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun UserDetailScreen(
    navigator: Navigator,
    userId: String,
    viewModel: UserDetailViewModel = hiltViewModel(),
    authViewModel: AuthViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val currentUser by authViewModel.currentUser.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(userId) {
        viewModel.loadUser(userId)
    }

    LaunchedEffect(uiState.error) {
        uiState.error?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearError()
        }
    }

    val passwordEmailSentMessage = stringResource(R.string.password_email_sent)
    LaunchedEffect(uiState.passwordEmailSentEventId) {
        val eventId = uiState.passwordEmailSentEventId ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(passwordEmailSentMessage)
        viewModel.clearPasswordEmailSent(eventId)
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
                    title = { Text(stringResource(R.string.user_permissions_title)) },
                    navigationIcon = {
                        IconButton(onClick = { navigator.goBack() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back_description))
                        }
                    }
                )
            }
        ) { padding ->
            UserDetailContent(
                modifier = Modifier.padding(padding),
                uiState = uiState,
                viewModel = viewModel,
                onUserUpdated = { updated ->
                    if (updated.id == currentUser?.id) {
                        authViewModel.refreshCurrentUser()
                    }
                }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UserDetailContent(
    modifier: Modifier = Modifier,
    uiState: UserDetailViewModel.UiState,
    viewModel: UserDetailViewModel,
    settingsViewModel: SettingsViewModel = hiltViewModel(),
    onUserUpdated: (User) -> Unit = {}
) {
    val backendUrl by settingsViewModel.backendUrl.collectAsStateWithLifecycle(
        initialValue = org.friesoft.porturl.data.repository.SettingsRepository.DEFAULT_BACKEND_URL
    )
    var showEditDialog by remember { mutableStateOf(false) }

    val user = uiState.user
    if (showEditDialog && user != null) {
        EditUserDialog(
            user = user,
            backendUrl = backendUrl,
            isSaving = uiState.isSaving,
            onDismiss = { if (!uiState.isSaving) showEditDialog = false },
            onSave = { username, email, firstName, lastName, newImageUri, removeImage ->
                viewModel.updateUser(
                    username = username,
                    email = email,
                    firstName = firstName,
                    lastName = lastName,
                    newImageUri = newImageUri,
                    removeImage = removeImage,
                    onSuccess = { updated ->
                        showEditDialog = false
                        onUserUpdated(updated)
                    }
                )
            }
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (uiState.isLoading) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    val fullName = user?.fullName().orEmpty()
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        UserAvatar(
                            currentUser = user,
                            backendUrl = backendUrl,
                            size = 80.dp
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = user?.displayName().orEmpty(),
                            style = MaterialTheme.typography.headlineSmall
                        )
                        if (fullName.isNotEmpty() && !user?.username.isNullOrBlank()) {
                            Text(
                                text = "@${user.username}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        user?.email?.takeIf { it.isNotBlank() }?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (user != null) {
                            Spacer(modifier = Modifier.height(12.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(onClick = { showEditDialog = true }) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.edit_user_title))
                                }
                                OutlinedButton(
                                    onClick = { viewModel.sendPasswordEmail() },
                                    enabled = !user.email.isNullOrBlank() && !uiState.isSendingPasswordEmail
                                ) {
                                    if (uiState.isSendingPasswordEmail) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.LockReset,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.send_password_email))
                                }
                            }
                        }
                        if (uiState.userRoles.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                uiState.userRoles.forEach { role ->
                                    SuggestionChip(
                                        onClick = { },
                                        label = { Text(role) },
                                        modifier = Modifier.padding(horizontal = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                if (user != null) {
                    item {
                        Text(
                            text = stringResource(R.string.user_permissions_title),
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }

                    items(uiState.allApplications) { appWithRoles ->
                        appWithRoles.application?.let { app ->
                            AppPermissionItem(
                                app = app,
                                availableRoles = appWithRoles.availableRoles ?: emptyList(),
                                hasAccess = viewModel.hasAccess(app),
                                onAccessToggle = { isChecked -> viewModel.toggleAccess(app, isChecked) },
                                hasRole = { role -> viewModel.hasRole(app, role) },
                                onRoleToggle = { role, isChecked -> viewModel.toggleRole(app, role, isChecked) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditUserDialog(
    user: User,
    backendUrl: String,
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onSave: (
        username: String,
        email: String,
        firstName: String?,
        lastName: String?,
        newImageUri: Uri?,
        removeImage: Boolean
    ) -> Unit
) {
    var username by remember(user.id) { mutableStateOf(user.username) }
    var firstName by remember(user.id) { mutableStateOf(user.firstName.orEmpty()) }
    var lastName by remember(user.id) { mutableStateOf(user.lastName.orEmpty()) }
    var email by remember(user.id) { mutableStateOf(user.email.orEmpty()) }
    val isEmailValid = isValidEmail(email)
    val canSave = username.trim().length >= 3 && isEmailValid
    var selectedImageUri by remember(user.id) { mutableStateOf<Uri?>(null) }
    var removeImage by remember(user.id) { mutableStateOf(false) }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            selectedImageUri = uri
            removeImage = false
        }
    }

    val hasAnyImage = selectedImageUri != null || (!removeImage && !user.imageUrl.isNullOrBlank())
    val previewUser = user.copy(
        username = username.trim().ifEmpty { user.username },
        firstName = firstName.trim().ifBlank { null },
        lastName = lastName.trim().ifBlank { null },
        email = email.trim().ifBlank { null }
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.edit_user_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(contentAlignment = Alignment.BottomEnd) {
                    UserAvatar(
                        currentUser = previewUser,
                        backendUrl = backendUrl,
                        size = 88.dp,
                        imageModelOverride = selectedImageUri,
                        hideRemoteImage = removeImage
                    )
                    FilledIconButton(
                        onClick = { imagePickerLauncher.launch("image/*") },
                        enabled = !isSaving,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            Icons.Default.PhotoCamera,
                            contentDescription = stringResource(R.string.change_profile_picture),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                if (hasAnyImage) {
                    TextButton(
                        onClick = {
                            selectedImageUri = null
                            removeImage = true
                        },
                        enabled = !isSaving
                    ) {
                        Text(
                            text = stringResource(R.string.remove_profile_picture),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(stringResource(R.string.user_username_label)) },
                    singleLine = true,
                    enabled = !isSaving,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = firstName,
                    onValueChange = { firstName = it },
                    label = { Text(stringResource(R.string.user_first_name_label)) },
                    singleLine = true,
                    enabled = !isSaving,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = lastName,
                    onValueChange = { lastName = it },
                    label = { Text(stringResource(R.string.user_last_name_label)) },
                    singleLine = true,
                    enabled = !isSaving,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text(stringResource(R.string.user_email_label) + " *") },
                    singleLine = true,
                    enabled = !isSaving,
                    isError = !isEmailValid,
                    supportingText = if (!isEmailValid) {
                        { Text(stringResource(R.string.user_email_invalid)) }
                    } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (canSave) {
                        onSave(
                            username.trim(),
                            email.trim(),
                            firstName.trim().ifBlank { null },
                            lastName.trim().ifBlank { null },
                            selectedImageUri,
                            removeImage
                        )
                    }
                },
                enabled = !isSaving && canSave
            ) {
                if (isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Text(stringResource(R.string.save))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSaving) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppPermissionItem(
    app: Application,
    availableRoles: List<String>,
    hasAccess: Boolean,
    onAccessToggle: (Boolean) -> Unit,
    hasRole: (String) -> Boolean,
    onRoleToggle: (String, Boolean) -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = app.name ?: "", style = MaterialTheme.typography.titleMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(id = R.string.user_permissions_grant_access),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(end = 8.dp)
                    )
                    Switch(
                        checked = hasAccess,
                        onCheckedChange = onAccessToggle
                    )
                }
            }
            Spacer(Modifier.height(8.dp))

            if (availableRoles.isEmpty()) {
                Text(stringResource(R.string.no_roles_defined), style = MaterialTheme.typography.bodySmall)
            } else {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    availableRoles.forEach { role ->
                        val isChecked = hasRole(role)
                        FilterChip(
                            selected = isChecked,
                            onClick = { onRoleToggle(role, !isChecked) },
                            label = { Text(role) },
                            leadingIcon = if (isChecked) {
                                { Icon(Icons.Default.Check, contentDescription = null) }
                            } else null
                        )
                    }
                }
            }
        }
    }
}
