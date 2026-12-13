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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.*
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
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
import org.friesoft.porturl.client.model.User
import org.friesoft.porturl.ui.components.PortUrlTopAppBar
import org.friesoft.porturl.ui.components.UserAvatar
import org.friesoft.porturl.ui.components.displayName
import org.friesoft.porturl.ui.components.fullName
import org.friesoft.porturl.ui.navigation.Navigator
import org.friesoft.porturl.ui.navigation.Routes
import org.friesoft.porturl.ui.utils.isValidEmail
import org.friesoft.porturl.viewmodels.AuthViewModel
import org.friesoft.porturl.viewmodels.SettingsViewModel
import org.friesoft.porturl.viewmodels.UserDetailViewModel
import org.friesoft.porturl.viewmodels.UserListViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserListScreen(
    navigator: Navigator,
    windowSizeClass: WindowWidthSizeClass,
    viewModel: UserListViewModel = hiltViewModel(),
    authViewModel: AuthViewModel = hiltViewModel(),
    settingsViewModel: SettingsViewModel = hiltViewModel(),
    userDetailViewModel: UserDetailViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val currentUser by authViewModel.currentUser.collectAsStateWithLifecycle()
    val backendUrl by settingsViewModel.backendUrl.collectAsStateWithLifecycle(
        initialValue = org.friesoft.porturl.data.repository.SettingsRepository.DEFAULT_BACKEND_URL
    )
    val userDetailUiState by userDetailViewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    val isExpanded = windowSizeClass == WindowWidthSizeClass.Expanded
    var userToDelete by remember { mutableStateOf<User?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.loadUsers(showLoading = false)
    }

    LaunchedEffect(uiState.error) {
        uiState.error?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearError()
        }
    }

    LaunchedEffect(userDetailUiState.error) {
        if (isExpanded) {
            userDetailUiState.error?.let {
                snackbarHostState.showSnackbar(it)
                userDetailViewModel.clearError()
            }
        }
    }

    val passwordEmailSentMessage = userDetailUiState.passwordEmailSentTo?.let {
        stringResource(R.string.password_email_sent, it)
    }
    LaunchedEffect(isExpanded, userDetailUiState.passwordEmailSentTo) {
        if (isExpanded) {
            val message = passwordEmailSentMessage ?: return@LaunchedEffect
            try {
                snackbarHostState.showSnackbar(message)
            } finally {
                userDetailViewModel.clearPasswordEmailSent()
            }
        }
    }

    if (showCreateDialog) {
        CreateUserDialog(
            backendUrl = backendUrl,
            isCreating = uiState.isCreating,
            onDismiss = { if (!uiState.isCreating) showCreateDialog = false },
            onCreate = { username, email, firstName, lastName, imageUri ->
                viewModel.createUser(
                    username = username,
                    email = email,
                    firstName = firstName,
                    lastName = lastName,
                    imageUri = imageUri,
                    onSuccess = { showCreateDialog = false }
                )
            }
        )
    }

    if (userToDelete != null) {
        AlertDialog(
            onDismissRequest = { userToDelete = null },
            title = { Text(stringResource(R.string.delete_user_title)) },
            text = { Text(stringResource(R.string.delete_user_confirmation, userToDelete?.username ?: "")) },
            confirmButton = {
                TextButton(
                    onClick = {
                        userToDelete?.let { viewModel.deleteUser(it) }
                        userToDelete = null
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { userToDelete = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    LaunchedEffect(uiState.selectedUser?.id) {
        uiState.selectedUser?.id?.let {
            userDetailViewModel.loadUser(it.toString())
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                PortUrlTopAppBar(
                    title = { Text(stringResource(R.string.manage_users_title)) },
                    navigationIcon = {
                        IconButton(onClick = { navigator.goBack() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back_description))
                        }
                    }
                )
            },
            floatingActionButton = {
                FloatingActionButton(onClick = { showCreateDialog = true }) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(R.string.create_user_title))
                }
            },
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            containerColor = MaterialTheme.colorScheme.background
        ) { padding ->
            Row(modifier = Modifier.padding(padding).fillMaxSize()) {
                // List Pane
                Box(
                    modifier = Modifier
                        .weight(if (isExpanded) 0.4f else 1f)
                        .fillMaxHeight()
                ) {
                    if (uiState.isLoading) {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(uiState.users, key = { it.id ?: it.username }) { user ->
                                val isCurrent = user.id == currentUser?.id
                                val isSelected = user.id == uiState.selectedUser?.id
                                UserItem(
                                    user = user,
                                    isCurrent = isCurrent,
                                    isSelected = isExpanded && isSelected,
                                    backendUrl = backendUrl,
                                    onClick = {
                                        if (isExpanded) {
                                            viewModel.selectUser(user)
                                        } else {
                                            navigator.navigate(Routes.UserDetail(user.id.toString()))
                                        }
                                    },
                                    onDelete = {
                                        userToDelete = user
                                    }
                                )
                            }
                        }
                    }
                }

                // Detail Pane (Only in Expanded)
                if (isExpanded) {
                    VerticalDivider()
                    Box(
                        modifier = Modifier
                            .weight(0.6f)
                            .fillMaxHeight()
                    ) {
                        if (uiState.selectedUser != null) {
                            UserDetailContent(
                                uiState = userDetailUiState,
                                viewModel = userDetailViewModel,
                                settingsViewModel = settingsViewModel,
                                onUserUpdated = { updated ->
                                    viewModel.refreshUserInList(updated)
                                    if (updated.id == currentUser?.id) {
                                        authViewModel.refreshCurrentUser()
                                    }
                                }
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.select_user_hint),
                                modifier = Modifier.align(Alignment.Center),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CreateUserDialog(
    backendUrl: String,
    isCreating: Boolean,
    onDismiss: () -> Unit,
    onCreate: (username: String, email: String, firstName: String?, lastName: String?, imageUri: Uri?) -> Unit
) {
    var newUsername by remember { mutableStateOf("") }
    var newFirstName by remember { mutableStateOf("") }
    var newLastName by remember { mutableStateOf("") }
    var newEmail by remember { mutableStateOf("") }
    val isEmailValid = isValidEmail(newEmail)
    val showEmailError = newEmail.isNotBlank() && !isEmailValid
    val canCreate = newUsername.trim().length >= 3 && isEmailValid
    var selectedImageUri by remember { mutableStateOf<Uri?>(null) }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            selectedImageUri = uri
        }
    }

    val previewUser = User(
        username = newUsername.trim().ifEmpty { "?" },
        firstName = newFirstName.trim().ifBlank { null },
        lastName = newLastName.trim().ifBlank { null },
        email = newEmail.trim().ifBlank { null }
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.create_user_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(contentAlignment = Alignment.BottomEnd) {
                    UserAvatar(
                        currentUser = if (newUsername.isBlank() && newFirstName.isBlank() && newLastName.isBlank()) null else previewUser,
                        backendUrl = backendUrl,
                        size = 88.dp,
                        imageModelOverride = selectedImageUri
                    )
                    FilledIconButton(
                        onClick = { imagePickerLauncher.launch("image/*") },
                        enabled = !isCreating,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            Icons.Default.PhotoCamera,
                            contentDescription = stringResource(R.string.change_profile_picture),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                if (selectedImageUri != null) {
                    TextButton(
                        onClick = { selectedImageUri = null },
                        enabled = !isCreating
                    ) {
                        Text(
                            text = stringResource(R.string.remove_profile_picture),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                OutlinedTextField(
                    value = newUsername,
                    onValueChange = { newUsername = it },
                    label = { Text(stringResource(R.string.user_username_label)) },
                    singleLine = true,
                    enabled = !isCreating,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = newFirstName,
                    onValueChange = { newFirstName = it },
                    label = { Text(stringResource(R.string.user_first_name_label)) },
                    singleLine = true,
                    enabled = !isCreating,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = newLastName,
                    onValueChange = { newLastName = it },
                    label = { Text(stringResource(R.string.user_last_name_label)) },
                    singleLine = true,
                    enabled = !isCreating,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = newEmail,
                    onValueChange = { newEmail = it },
                    label = { Text(stringResource(R.string.user_email_label) + " *") },
                    singleLine = true,
                    enabled = !isCreating,
                    isError = showEmailError,
                    supportingText = {
                        Text(
                            stringResource(
                                if (showEmailError) R.string.user_email_invalid
                                else R.string.user_email_password_hint
                            )
                        )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (canCreate) {
                        onCreate(
                            newUsername.trim(),
                            newEmail.trim(),
                            newFirstName.trim().ifBlank { null },
                            newLastName.trim().ifBlank { null },
                            selectedImageUri
                        )
                    }
                },
                enabled = !isCreating && canCreate
            ) {
                if (isCreating) {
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
            TextButton(onClick = onDismiss, enabled = !isCreating) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@Composable
fun UserItem(
    user: User,
    isCurrent: Boolean,
    isSelected: Boolean,
    backendUrl: String,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    val fullName = user.fullName()
    val primaryLabel = user.displayName()
    val secondaryLabel = if (fullName.isNotEmpty()) {
        listOfNotNull(user.username.takeIf { it.isNotBlank() }, user.email?.takeIf { it.isNotBlank() })
            .joinToString(" · ")
    } else {
        user.email.orEmpty()
    }

    ElevatedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer
            } else if (isCurrent) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                CardDefaults.elevatedCardColors().containerColor
            }
        )
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            UserAvatar(
                currentUser = user,
                backendUrl = backendUrl,
                size = 40.dp
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = primaryLabel,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                )
                if (secondaryLabel.isNotBlank()) {
                    Text(
                        text = secondaryLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f) else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = "ID: ${user.id}${if (isCurrent) " (${stringResource(R.string.you_label)})" else ""}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f) else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!isCurrent) {
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = stringResource(R.string.delete_user_title),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}
