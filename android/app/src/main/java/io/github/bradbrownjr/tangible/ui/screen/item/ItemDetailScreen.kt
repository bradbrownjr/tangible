package io.github.bradbrownjr.tangible.ui.screen.item

import android.app.PendingIntent
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.nfc.NfcAdapter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import coil.compose.rememberAsyncImagePainter
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.bradbrownjr.tangible.R
import io.github.bradbrownjr.tangible.data.remote.ItemDto
import io.github.bradbrownjr.tangible.data.remote.LocationDto
import io.github.bradbrownjr.tangible.data.remote.ManualBundleDto
import io.github.bradbrownjr.tangible.data.remote.PhotoDto
import io.github.bradbrownjr.tangible.data.remote.ServerStatus
import io.github.bradbrownjr.tangible.data.repo.ItemRepository
import io.github.bradbrownjr.tangible.data.repo.LocationRepository
import io.github.bradbrownjr.tangible.data.repo.BundleRepository
import io.github.bradbrownjr.tangible.data.repo.PhotoRepository
import io.github.bradbrownjr.tangible.data.repo.ThumbnailRepository
import io.github.bradbrownjr.tangible.nfc.NfcManager
import io.github.bradbrownjr.tangible.ui.ChangeError
import io.github.bradbrownjr.tangible.ui.LoadErrorMessage
import io.github.bradbrownjr.tangible.ui.OfflineBanner
import io.github.bradbrownjr.tangible.ui.UiError
import io.github.bradbrownjr.tangible.ui.backOnline
import io.github.bradbrownjr.tangible.ui.changeText
import io.github.bradbrownjr.tangible.ui.toUiError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import java.io.File
import javax.inject.Inject

data class ItemDetailUi(
    val item: ItemDto? = null,
    val loading: Boolean = true,
    val saving: Boolean = false,
    val editing: Boolean = false,
    /** Why there is nothing to show. */
    val loadError: UiError? = null,
    /** Why the last change failed. */
    val error: UiError? = null,
    val form: ItemForm = ItemForm(),
    // Photos
    val photos: List<PhotoDto> = emptyList(),
    val photosLoading: Boolean = false,
    val fullScreenPhoto: PhotoDto? = null,
    val locations: List<LocationDto> = emptyList(),
    val bundles: List<ManualBundleDto> = emptyList(),
)

@HiltViewModel
class ItemDetailViewModel @Inject constructor(
    private val items: ItemRepository,
    private val photos: PhotoRepository,
    private val locations: LocationRepository,
    private val bundles: BundleRepository,
    private val thumbnails: ThumbnailRepository,
    serverStatus: ServerStatus,
    savedState: SavedStateHandle,
) : ViewModel() {
    private val itemId: String = savedState.get<String>("itemId").orEmpty()
    private val _state = MutableStateFlow(ItemDetailUi())
    val state: StateFlow<ItemDetailUi> = _state.asStateFlow()

    init {
        // A missing row means "not saved" and never "deleted": load() finds that out.
        viewModelScope.launch { items.observe(itemId).filterNotNull().collect(::show) }
        viewModelScope.launch {
            items.observe(itemId).mapNotNull { it?.collection_id }.distinctUntilChanged()
                .collectLatest { collectionId ->
                    launch { quietly { locations.refresh(collectionId) } }
                    locations.observeTree(collectionId).collect { tree -> _state.update { it.copy(locations = tree) } }
                }
        }
        viewModelScope.launch {
            photos.observe(itemId).collect { list -> _state.update { it.copy(photos = list) } }
        }
        viewModelScope.launch {
            bundles.observeForItem(itemId).collect { list -> _state.update { it.copy(bundles = list) } }
        }
        viewModelScope.launch { serverStatus.backOnline.collect { load() } }
        load()
    }

    private fun show(item: ItemDto) = _state.update { s ->
        val first = s.item == null
        s.copy(
            item = item,
            loading = false,
            loadError = null,
            editing = first || s.editing,
            form = if (first) item.toForm() else s.form.rebase(s.item!!.toForm(), item.toForm()),
        )
    }

    fun load() {
        _state.update { it.copy(loading = it.item == null, loadError = null) }
        viewModelScope.launch {
            try {
                show(items.refresh(itemId))
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // Keep showing the saved copy. There is none if the server just said the item is gone.
                val saved = items.observe(itemId).first() != null
                _state.update { s ->
                    if (saved) s.copy(loading = false)
                    else s.copy(item = null, editing = false, loading = false, loadError = t.toUiError())
                }
            }
        }
        loadPhotos()
        viewModelScope.launch { quietly { bundles.refreshForItem(itemId) } }
    }

    private fun loadPhotos() {
        _state.update { it.copy(photosLoading = true) }
        viewModelScope.launch {
            quietly { photos.refresh(itemId) }
            _state.update { it.copy(photosLoading = false) }
        }
    }

    /** For the parts of the page that are simply left as they were when they cannot be loaded. */
    private suspend fun quietly(refresh: suspend () -> Unit) {
        try {
            refresh()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
        }
    }

    fun deletePhoto(photoId: String) = change { photos.delete(itemId, photoId); loadPhotos() }

    fun uploadPhoto(bytes: ByteArray, mimeType: String) =
        change { photos.upload(itemId, bytes, mimeType); loadPhotos() }

    private fun change(send: suspend () -> Unit) {
        _state.update { it.copy(error = null) }
        viewModelScope.launch {
            try {
                send()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _state.update { it.copy(error = t.toUiError()) }
            }
        }
    }

    fun clearError() = _state.update { it.copy(error = null) }

    /** The saved thumbnail of the photo. The file may not exist. */
    fun thumbnail(photo: PhotoDto): File = thumbnails.file(photo.id)

    fun openFullScreen(photo: PhotoDto) = _state.update { it.copy(fullScreenPhoto = photo) }

    fun closeFullScreen() = _state.update { it.copy(fullScreenPhoto = null) }

    fun edit(change: ItemForm.() -> ItemForm) = _state.update { it.copy(form = it.form.change()) }

    fun save() {
        val s = _state.value
        val item = s.item ?: return
        if (s.saving || s.form.title.isBlank()) return
        _state.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            try {
                val old = item.toForm()
                val changes = s.form.changesSince(old).toMutableMap()
                val brand = s.form.brand.trim()
                if (brand != old.brand.trim()) {
                    // attrs is replaced as a whole, so start from the server's current one.
                    val attrs = items.refresh(itemId).attrs - "brand"
                    changes["attrs"] = if (brand.isEmpty()) attrs else attrs + ("brand" to brand)
                }
                if (changes.isNotEmpty()) show(items.updateFields(itemId, changes))
                _state.update { it.copy(saving = false, editing = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _state.update { it.copy(saving = false, error = t.toUiError()) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ItemDetailScreen(
    onBack: () -> Unit,
    vm: ItemDetailViewModel = hiltViewModel(),
) {
    val s by vm.state.collectAsState()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    // The edit sheet covers the snackbar, so it shows the error itself.
    val errorText = s.error?.takeIf { !s.editing }?.changeText()
    LaunchedEffect(errorText) {
        if (errorText != null) {
            snackbarHostState.showSnackbar(errorText)
            vm.clearError()
        }
    }
    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        val cr = context.contentResolver
        val mimeType = cr.getType(uri) ?: "image/jpeg"
        val bytes = cr.openInputStream(uri)?.readBytes() ?: return@rememberLauncherForActivityResult
        vm.uploadPhoto(bytes, mimeType)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(s.item?.title ?: stringResource(R.string.item_default_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                    }
                },
            )
        },
    ) { padding ->
        when {
            s.loading -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            s.item == null -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                s.loadError?.let { LoadErrorMessage(it, onRetry = vm::load) }
            }
            else -> Column(Modifier.padding(padding)) {
                OfflineBanner()
                DetailView(s, vm, onAddPhoto = { galleryLauncher.launch("image/*") })
            }
        }

        // Full-screen photo viewer
        s.fullScreenPhoto?.let { photo ->
            Dialog(
                onDismissRequest = vm::closeFullScreen,
                properties = DialogProperties(usePlatformDefaultWidth = false),
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    PhotoImage(photo, vm.thumbnail(photo), ContentScale.Fit)
                    IconButton(
                        onClick = vm::closeFullScreen,
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                    ) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.close), tint = androidx.compose.ui.graphics.Color.White)
                    }
                }
            }
        }
    }

    // Edit bottom sheet — always shown once item is loaded
    if (s.editing) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val scope = rememberCoroutineScope()
        EditItemSheet(s, vm, sheetState, scope, onAddPhoto = { galleryLauncher.launch("image/*") }, onBack = onBack)
    }
}

@Composable
private fun DetailView(s: ItemDetailUi, vm: ItemDetailViewModel, onAddPhoto: () -> Unit, modifier: Modifier = Modifier) {
    val item = s.item ?: return

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        ItemPhotos(s, vm, onAddPhoto)

        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            (item.attrs["brand"] as? String)?.takeIf { it.isNotBlank() }?.let { Field(stringResource(R.string.brand), it) }
            val isMediaItem = item.category_slug?.split('.')?.firstOrNull() in setOf("music", "books", "movies", "games")
            if (isMediaItem) {
                item.subtitle?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item.category_slug?.let { Field(stringResource(R.string.category), it) }
            Field(stringResource(R.string.quantity), item.quantity.toString())
            item.condition?.takeIf { it.isNotBlank() }?.let { Field(stringResource(R.string.condition), it) }
            item.location_path?.takeIf { it.isNotEmpty() }?.let { Field(stringResource(R.string.location), it.joinToString(" / ")) }
            item.purchase_price?.let { Field(stringResource(R.string.purchase_price), formatPrice(it, item.currency)) }
            item.current_value?.let { Field(stringResource(R.string.current_value), formatPrice(it, item.currency)) }
            item.notes?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.notes), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
            ManualsAndNfc(s, item)
        }
    }
}

@Composable
private fun ItemPhotos(s: ItemDetailUi, vm: ItemDetailViewModel, onAddPhoto: () -> Unit) {
    PhotoStrip(
        photos = s.photos,
        loading = s.photosLoading,
        thumbnail = vm::thumbnail,
        onPhotoClick = vm::openFullScreen,
        onPhotoDelete = { photo ->
            if (photo.id.isNotEmpty()) vm.deletePhoto(photo.id)
        },
        onAddPhoto = onAddPhoto,
    )
}

@Composable
private fun ManualsAndNfc(s: ItemDetailUi, item: ItemDto) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (s.bundles.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.manuals), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            s.bundles.forEach { b ->
                Text(b.title, style = MaterialTheme.typography.bodyMedium)
                if (!b.description.isNullOrBlank()) {
                    Text(b.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (b.assets.isNotEmpty()) {
                    Text(
                        pluralStringResource(R.plurals.asset_count, b.assets.size, b.assets.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        NfcWriteSection(itemId = item.id)
    }
}

@Composable
private fun NfcWriteSection(itemId: String) {
    val context = LocalContext.current
    val nfcAdapter = remember { NfcAdapter.getDefaultAdapter(context) }
    var showDialog by remember { mutableStateOf(false) }
    var nfcMessage by remember { mutableStateOf<String?>(null) }
    val writeSuccessMsg = stringResource(R.string.nfc_write_success)
    val writeFailedPrefix = stringResource(R.string.nfc_write_failed_prefix)

    // Collect write results when dialog is open.
    LaunchedEffect(showDialog) {
        if (!showDialog) return@LaunchedEffect
        NfcManager.writeResult.collect { result ->
            nfcMessage = when (result) {
                is NfcManager.WriteResult.Success -> writeSuccessMsg
                is NfcManager.WriteResult.Failure -> "$writeFailedPrefix${result.message}"
            }
            NfcManager.pendingWriteItemId = null
        }
    }

    if (showDialog) {
        // Enable foreground NFC dispatch while dialog is open.
        DisposableEffect(Unit) {
            val activity = context as? android.app.Activity
            if (activity != null && nfcAdapter != null) {
                NfcManager.pendingWriteItemId = itemId
                val intent = Intent(activity, activity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                val pi = PendingIntent.getActivity(
                    activity, 0, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                val filters = arrayOf(IntentFilter(NfcAdapter.ACTION_TAG_DISCOVERED))
                nfcAdapter.enableForegroundDispatch(activity, pi, filters, null)
            }
            onDispose {
                NfcManager.pendingWriteItemId = null
                if (activity != null && nfcAdapter != null) {
                    nfcAdapter.disableForegroundDispatch(activity)
                }
            }
        }

        AlertDialog(
            onDismissRequest = { showDialog = false; nfcMessage = null },
            title = { Text(stringResource(R.string.write_nfc_tag)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (nfcMessage != null) {
                        Text(nfcMessage!!, style = MaterialTheme.typography.bodyMedium)
                    } else {
                        CircularProgressIndicator(Modifier.size(20.dp).align(Alignment.CenterHorizontally), strokeWidth = 2.dp)
                        Text(
                            stringResource(R.string.nfc_write_instructions),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showDialog = false; nfcMessage = null }) { Text(stringResource(R.string.done)) }
            },
        )
    }

    if (nfcAdapter == null) {
        Text(
            stringResource(R.string.nfc_not_available),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        OutlinedButton(
            onClick = { showDialog = true },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.write_nfc_tag))
        }
    }
}

/** The photo, or its thumbnail while it is loading and when it cannot be loaded. */
@Composable
private fun PhotoImage(photo: PhotoDto, thumbnail: File, contentScale: ContentScale) {
    val small = rememberAsyncImagePainter(thumbnail, contentScale = contentScale)
    AsyncImage(
        model = "http://localhost/api/photos/${photo.id}/download",
        contentDescription = null,
        placeholder = small,
        error = small,
        contentScale = contentScale,
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
private fun PhotoStrip(
    photos: List<PhotoDto>,
    thumbnail: (PhotoDto) -> File,
    loading: Boolean,
    onPhotoClick: (PhotoDto) -> Unit,
    onPhotoDelete: (PhotoDto) -> Unit,
    onAddPhoto: () -> Unit,
) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .height(120.dp)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(photos, key = { it.id }) { photo ->
            Box(
                modifier = Modifier
                    .size(108.dp)
                    .clickable { onPhotoClick(photo) },
            ) {
                PhotoImage(photo, thumbnail(photo), ContentScale.Crop)
                IconButton(
                    onClick = { onPhotoDelete(photo) },
                    modifier = Modifier.align(Alignment.TopEnd).size(28.dp),
                ) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = stringResource(R.string.cd_delete_photo),
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        item {
            if (loading) {
                Box(Modifier.size(108.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                }
            } else {
                OutlinedButton(
                    onClick = onAddPhoto,
                    modifier = Modifier.size(108.dp),
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.AddAPhoto, contentDescription = stringResource(R.string.cd_add_photo))
                    }
                }
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun Field(label: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(min = 120.dp),
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun formatPrice(amount: Double, currency: String?): String =
    if (currency != null) "$amount $currency" else amount.toString()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditItemSheet(
    s: ItemDetailUi,
    vm: ItemDetailViewModel,
    sheetState: SheetState,
    scope: CoroutineScope,
    onAddPhoto: () -> Unit,
    onBack: () -> Unit,
) {
    var locationMenuOpen by remember { mutableStateOf(false) }
    val flat = remember(s.locations) {
        val out = mutableListOf<Pair<Int, LocationDto>>()
        fun walk(node: LocationDto, depth: Int) {
            out.add(depth to node)
            node.children.forEach { walk(it, depth + 1) }
        }
        s.locations.forEach { walk(it, 0) }
        out
    }
    val noLocation = stringResource(R.string.no_location)
    val selectedName = flat.firstOrNull { it.second.id == s.form.locationId }?.second?.name
        // The collection's locations may not be on the phone, but the item knows the name of its own.
        ?: s.item?.takeIf { it.location_id == s.form.locationId }?.location_path?.lastOrNull()
        ?: noLocation

    ModalBottomSheet(
        onDismissRequest = onBack,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.edit_item),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            if (s.error == null) OfflineBanner() else ChangeError(s.error)
            // The sheet covers the page, which has these three as well.
            ItemPhotos(s, vm, onAddPhoto)
            OutlinedTextField(
                value = s.form.brand,
                onValueChange = { vm.edit { copy(brand = it) } },
                label = { Text(stringResource(R.string.brand_optional)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = s.form.title,
                onValueChange = { vm.edit { copy(title = it) } },
                label = { Text(stringResource(R.string.title_required)) },
                isError = s.form.title.isBlank(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            val isMediaCategory = s.item?.category_slug?.split('.')?.firstOrNull() in setOf("music", "books", "movies", "games")
            if (isMediaCategory) {
                OutlinedTextField(
                    value = s.form.subtitle,
                    onValueChange = { vm.edit { copy(subtitle = it) } },
                    label = { Text(stringResource(R.string.subtitle)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            OutlinedTextField(
                value = s.form.notes,
                onValueChange = { vm.edit { copy(notes = it) } },
                label = { Text(stringResource(R.string.notes)) },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = s.form.condition,
                    onValueChange = { vm.edit { copy(condition = it) } },
                    label = { Text(stringResource(R.string.condition)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = s.form.quantity,
                    onValueChange = { vm.edit { copy(quantity = it.filter { c -> c.isDigit() }) } },
                    label = { Text(stringResource(R.string.qty)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.width(72.dp),
                )
            }
            Box(modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { locationMenuOpen = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.location_button, selectedName))
                }
                DropdownMenu(
                    expanded = locationMenuOpen,
                    onDismissRequest = { locationMenuOpen = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(noLocation) },
                        onClick = { vm.edit { copy(locationId = "") }; locationMenuOpen = false },
                    )
                    flat.forEach { (depth, loc) ->
                        DropdownMenuItem(
                            text = { Text("${"  ".repeat(depth)}${loc.name}") },
                            onClick = { vm.edit { copy(locationId = loc.id) }; locationMenuOpen = false },
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = s.form.purchasePrice,
                    onValueChange = { vm.edit { copy(purchasePrice = it) } },
                    label = { Text(stringResource(R.string.purchase_price)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = s.form.currentValue,
                    onValueChange = { vm.edit { copy(currentValue = it) } },
                    label = { Text(stringResource(R.string.current_value)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
            }
            OutlinedTextField(
                value = s.form.currency,
                onValueChange = { vm.edit { copy(currency = it.take(3).uppercase()) } },
                label = { Text(stringResource(R.string.currency_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            s.item?.let { ManualsAndNfc(s, it) }
        }
        // Always in view, however long the form is.
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = vm::save,
                enabled = !s.saving && s.form.title.isNotBlank(),
                modifier = Modifier.weight(1f),
            ) {
                if (s.saving) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Text(stringResource(R.string.save))
                }
            }
            OutlinedButton(
                onClick = onBack,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.cancel))
            }
        }
    }
}
