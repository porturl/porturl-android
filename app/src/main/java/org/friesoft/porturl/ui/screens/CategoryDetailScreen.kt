package org.friesoft.porturl.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.collectLatest
import org.friesoft.porturl.R
import org.friesoft.porturl.client.model.Category
import org.friesoft.porturl.ui.navigation.Navigator
import org.friesoft.porturl.viewmodels.AppSharedViewModel
import org.friesoft.porturl.viewmodels.AuthViewModel
import org.friesoft.porturl.viewmodels.CategoryDetailViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryDetailScreen(
    navigator: Navigator,
    categoryId: Long,
    sharedViewModel: AppSharedViewModel,
    viewModel: CategoryDetailViewModel = hiltViewModel(key = categoryId.toString()),
    authViewModel: AuthViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isAdmin by authViewModel.isAdmin.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(categoryId) {
        viewModel.loadCategory(categoryId)
    }

    LaunchedEffect(Unit) {
        viewModel.finishScreen.collect {
            if (it) {
                sharedViewModel.triggerRefreshAppList()
                sharedViewModel.closeCategoryDetail()
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.errorMessage.collectLatest { message ->
            if (message.isNotBlank()) snackbarHostState.showSnackbar(message)
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surface
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
        ) {
            when (val state = uiState) {
                is CategoryDetailViewModel.UiState.Loading -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }
                is CategoryDetailViewModel.UiState.Success -> {
                    val isNewCategory = state.category.id == null
                    var category by remember(state.category, isAdmin) {
                        mutableStateOf(
                            if (isNewCategory && !isAdmin) {
                                state.category.copy(isPersonal = true)
                            } else {
                                state.category
                            }
                        )
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        OutlinedTextField(
                            value = category.name ?: "",
                            onValueChange = { category = category.copy(name = it) },
                            label = { Text(stringResource(id = R.string.category_detail_name_label)) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = category.description ?: "",
                            onValueChange = { category = category.copy(description = it) },
                            label = { Text(stringResource(id = R.string.category_detail_description_label)) },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 3
                        )

                        Text(
                            text = stringResource(id = R.string.category_detail_sort_mode_label),
                            style = MaterialTheme.typography.titleMedium
                        )
                        var expanded by remember { mutableStateOf(false) }
                        Box {
                            OutlinedButton(
                                onClick = { expanded = true },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    when (category.applicationSortMode) {
                                        Category.ApplicationSortMode.ALPHABETICAL -> stringResource(id = R.string.sort_mode_alphabetical)
                                        else -> stringResource(id = R.string.sort_mode_custom)
                                    }
                                )
                            }
                            DropdownMenu(
                                expanded = expanded,
                                onDismissRequest = { expanded = false },
                                shape = MaterialTheme.shapes.extraLarge
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(id = R.string.sort_mode_custom)) },
                                    onClick = {
                                        category = category.copy(applicationSortMode = Category.ApplicationSortMode.CUSTOM)
                                        expanded = false
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(id = R.string.sort_mode_alphabetical)) },
                                    onClick = {
                                        category = category.copy(applicationSortMode = Category.ApplicationSortMode.ALPHABETICAL)
                                        expanded = false
                                    }
                                )
                            }
                        }

                        if (isNewCategory) {
                            if (isAdmin) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = stringResource(id = R.string.category_personal_toggle),
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Switch(
                                        checked = category.isPersonal == true,
                                        onCheckedChange = { checked ->
                                            category = category.copy(isPersonal = checked)
                                        }
                                    )
                                }
                            } else {
                                Text(
                                    text = stringResource(id = R.string.category_personal_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Button(
                            onClick = { viewModel.saveCategory(category) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(stringResource(id = R.string.save))
                        }
                    }
                }
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }
}