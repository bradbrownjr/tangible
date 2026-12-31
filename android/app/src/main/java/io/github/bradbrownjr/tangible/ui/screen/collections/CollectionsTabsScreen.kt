package io.github.bradbrownjr.tangible.ui.screen.collections

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AssignmentTurnedIn
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.bradbrownjr.tangible.R
import io.github.bradbrownjr.tangible.data.remote.BarcodeLookupRequest
import io.github.bradbrownjr.tangible.data.remote.CategoryDto
import io.github.bradbrownjr.tangible.data.remote.CollectionDto
import io.github.bradbrownjr.tangible.data.remote.ItemDto
import io.github.bradbrownjr.tangible.data.remote.ItemTemplateDto
import io.github.bradbrownjr.tangible.data.remote.PairCreateRequest
import io.github.bradbrownjr.tangible.data.remote.ServerStatus
import io.github.bradbrownjr.tangible.data.remote.TangibleApi
import io.github.bradbrownjr.tangible.data.remote.UserListTypeDto
import io.github.bradbrownjr.tangible.data.repo.CategoryRepository
import io.github.bradbrownjr.tangible.data.repo.CollectionRepository
import io.github.bradbrownjr.tangible.data.repo.ItemRepository
import io.github.bradbrownjr.tangible.data.repo.putChanged
import io.github.bradbrownjr.tangible.data.repo.refreshEach
import io.github.bradbrownjr.tangible.ui.ChangeError
import io.github.bradbrownjr.tangible.ui.LoadErrorMessage
import io.github.bradbrownjr.tangible.ui.OfflineBanner
import io.github.bradbrownjr.tangible.ui.UiError
import io.github.bradbrownjr.tangible.ui.backOnline
import io.github.bradbrownjr.tangible.ui.changeText
import io.github.bradbrownjr.tangible.ui.toUiError
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Task
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.text.input.KeyboardType
import io.github.bradbrownjr.tangible.data.repo.ShoppingRepository
import io.github.bradbrownjr.tangible.data.repo.listFor

enum class ViewMode { LIST, GRID }

enum class WizardStep { CLOSED, PICK_PRESET, CONFIRM }

/**
 * Lightweight "Collections as swipeable tabs" home view.
 *
 * Each collection is a tab; the page beneath shows that collection's items as
 * a simple list or grid. Per-tab toolbar exposes edit/delete collection,
 * grid/list toggle, scan barcode (camera + image picker), and add item.
 * Tapping any item opens [io.github.bradbrownjr.tangible.ui.screen.item.ItemDetailScreen].
 */

data class CollectionsTabsUi(
    val collections: List<CollectionDto> = emptyList(),
    val itemsByCollection: Map<String, List<ItemDto>> = emptyMap(),
    val searchByCollection: Map<String, String> = emptyMap(),
    val refreshing: Boolean = false,
    /** Collections the server gave the items of since this screen opened. Only these are known to be empty. */
    val loaded: Set<String> = emptySet(),
    /** Why the last refresh failed. Only matters where nothing is saved. */
    val loadError: UiError? = null,
    /** Why the last change failed. */
    val error: UiError? = null,
    /** A dialog is sending. It stays open if that fails, and shows the error. */
    val saving: Boolean = false,
    val wizardStep: WizardStep = WizardStep.CLOSED,
    val presets: List<CategoryDto> = emptyList(),
    val selectedPreset: CategoryDto? = null,
    val newName: String = "",
    val newDescription: String = "",
    val pendingDeleteItem: ItemDto? = null,
    val pendingShoppingItem: ItemDto? = null,
    // Per-tab actions
    val editingCollection: CollectionDto? = null,
    val editName: String = "",
    val editDescription: String = "",
    val pendingDeleteCollection: CollectionDto? = null,
    val createItemForCollection: CollectionDto? = null,
    val newItemTitle: String = "",
    val newItemSubtitle: String = "",
    val newItemAttrs: Map<String, String> = emptyMap(),
    val templatesByCollection: Map<String, List<ItemTemplateDto>> = emptyMap(),
    val viewMode: ViewMode = ViewMode.LIST,
    /** Null until they were loaded once. */
    val lists: List<UserListTypeDto>? = null,
) {
    /** These stay open when a change fails, and show the error themselves. */
    val inputDialogOpen: Boolean
        get() = wizardStep == WizardStep.CONFIRM || editingCollection != null || createItemForCollection != null
}

@HiltViewModel
class CollectionsTabsViewModel @Inject constructor(
    private val collectionsRepo: CollectionRepository,
    private val itemsRepo: ItemRepository,
    private val categoryRepo: CategoryRepository,
    private val shoppingRepo: ShoppingRepository,
    private val api: TangibleApi,
    serverStatus: ServerStatus,
) : ViewModel() {
    private val _state = MutableStateFlow(CollectionsTabsUi())
    val state: StateFlow<CollectionsTabsUi> = _state.asStateFlow()

    private var refreshJob: Job? = null

    /** Goes up when a dialog opens or closes, so that a slow save closes only its own. */
    private var dialog = 0

    init {
        viewModelScope.launch {
            collectionsRepo.observe().collect { list -> _state.update { it.copy(collections = list) } }
        }
        viewModelScope.launch {
            itemsRepo.observeByCollection().collect { items -> _state.update { it.copy(itemsByCollection = items) } }
        }
        viewModelScope.launch {
            categoryRepo.observe().collect { cats ->
                _state.update { it.copy(presets = cats.filter { cat -> cat.parent_id == null }) }
            }
        }
        viewModelScope.launch {
            shoppingRepo.observeListTypes().collect { lists -> _state.update { it.copy(lists = lists) } }
        }
        viewModelScope.launch { serverStatus.backOnline.collect { refresh() } }
        refresh()
    }

    /**
     * Asks the server for the collections, and for the items of all of them, or
     * only of [collectionId] and those it did not give yet.
     */
    fun refresh(collectionId: String? = null) {
        refreshJob?.cancel()
        _state.update { it.copy(refreshing = true, loadError = null) }
        refreshJob = viewModelScope.launch {
            val failure = try {
                val loaded = _state.value.loaded
                val ids = collectionsRepo.refresh().map { it.id }
                    .filter { collectionId == null || it == collectionId || it !in loaded }
                refreshEach(
                    ids.map { id ->
                        suspend {
                            itemsRepo.refreshIn(id)
                            _state.update { it.copy(loaded = it.loaded + id) }
                        }
                    } + suspend { categoryRepo.refresh() } + suspend { shoppingRepo.refreshListTypes(); Unit },
                )
                null
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                t.toUiError()
            }
            _state.update { it.copy(refreshing = false, loadError = failure) }
        }
    }

    /** Sends a change. The saved copy, and so the screen, follows when it worked. */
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

    private fun newDialog() {
        dialog++
        _state.update { it.copy(saving = false, error = null) }
    }

    /** [change] for a dialog. [done] closes it, unless the user already did. */
    private fun save(done: () -> Unit, send: suspend () -> Unit) {
        if (_state.value.saving) return
        val own = dialog
        _state.update { it.copy(saving = true) }
        change {
            try {
                send()
                if (own == dialog) done()
            } finally {
                if (own == dialog) _state.update { it.copy(saving = false) }
            }
        }
    }

    fun clearError() = _state.update { it.copy(error = null) }

    fun openWizard() {
        newDialog()
        _state.value = _state.value.copy(
            wizardStep = WizardStep.PICK_PRESET,
            newName = "",
            newDescription = "",
            selectedPreset = null,
        )
    }
    fun closeWizard() {
        newDialog()
        _state.value = _state.value.copy(wizardStep = WizardStep.CLOSED)
    }
    fun pickPreset(cat: CategoryDto?) {
        _state.value = _state.value.copy(
            selectedPreset = cat,
            wizardStep = WizardStep.CONFIRM,
            newName = cat?.name ?: "",
        )
    }
    fun setNewName(v: String) { _state.value = _state.value.copy(newName = v) }
    fun setNewDescription(v: String) { _state.value = _state.value.copy(newDescription = v) }

    fun create() {
        val s = _state.value
        val name = s.newName.trim()
        if (name.isEmpty()) return
        save(done = ::closeWizard) {
            api.createPair(
                PairCreateRequest(
                    label = name,
                    category_slug = s.selectedPreset?.slug,
                    description = s.newDescription.takeIf { it.isNotBlank() },
                )
            )
            refresh()
        }
    }

    fun setSearch(collectionId: String, query: String) {
        _state.value = _state.value.copy(
            searchByCollection = _state.value.searchByCollection + (collectionId to query),
        )
    }

    fun confirmDelete(item: ItemDto) {
        _state.value = _state.value.copy(pendingDeleteItem = item)
    }

    fun cancelDelete() {
        _state.value = _state.value.copy(pendingDeleteItem = null)
    }

    fun executeDelete(item: ItemDto) {
        _state.value = _state.value.copy(pendingDeleteItem = null)
        change { itemsRepo.delete(item.id) }
    }

    fun confirmAddToList(item: ItemDto) {
        _state.value = _state.value.copy(pendingShoppingItem = item)
    }

    fun cancelAddToList() {
        _state.value = _state.value.copy(pendingShoppingItem = null)
    }

    fun executeAddToList(item: ItemDto, list: UserListTypeDto) {
        _state.value = _state.value.copy(pendingShoppingItem = null)
        change {
            shoppingRepo.addItem(
                collectionId = item.collection_id,
                name = item.title,
                quantity = item.quantity.coerceAtLeast(1),
                brand = item.attrs["brand"] as? String,
                notes = item.notes,
                categorySlug = item.category_slug,
                listType = list.slug,
            )
        }
    }

    fun executeMoveToList(item: ItemDto) {
        _state.value = _state.value.copy(pendingShoppingItem = null)
        change { shoppingRepo.moveItemToList(item.id) }
    }

    // ---- Edit collection ----
    fun startEditCollection(coll: CollectionDto) {
        newDialog()
        _state.value = _state.value.copy(
            editingCollection = coll,
            editName = coll.name,
            editDescription = coll.description.orEmpty(),
        )
    }
    fun setEditName(v: String) { _state.value = _state.value.copy(editName = v) }
    fun setEditDescription(v: String) { _state.value = _state.value.copy(editDescription = v) }
    fun cancelEditCollection() {
        newDialog()
        _state.value = _state.value.copy(editingCollection = null)
    }
    fun saveEditCollection() {
        val coll = _state.value.editingCollection ?: return
        if (_state.value.editName.isBlank()) return
        val changes = buildMap<String, Any?> {
            putChanged("name", _state.value.editName, coll.name)
            putChanged("description", _state.value.editDescription, coll.description)
        }
        save(done = ::cancelEditCollection) {
            if (changes.isNotEmpty()) collectionsRepo.updateFields(coll.id, changes)
        }
    }

    // ---- Delete collection ----
    fun confirmDeleteCollection(coll: CollectionDto) {
        _state.value = _state.value.copy(pendingDeleteCollection = coll)
    }
    fun cancelDeleteCollection() {
        _state.value = _state.value.copy(pendingDeleteCollection = null)
    }
    fun executeDeleteCollection() {
        val coll = _state.value.pendingDeleteCollection ?: return
        _state.value = _state.value.copy(pendingDeleteCollection = null)
        change { collectionsRepo.delete(coll.id) }
    }

    // ---- Create item ----
    fun showCreateItem(coll: CollectionDto) {
        newDialog()
        _state.value = _state.value.copy(
            createItemForCollection = coll,
            newItemTitle = "",
            newItemSubtitle = "",
            newItemAttrs = emptyMap(),
        )
        // Fetch templates for this collection if not yet loaded
        if (!_state.value.templatesByCollection.containsKey(coll.id)) {
            viewModelScope.launch {
                try {
                    val templates = api.getTemplates(coll.id)
                    _state.value = _state.value.copy(
                        templatesByCollection = _state.value.templatesByCollection + (coll.id to templates)
                    )
                } catch (_: Throwable) { /* templates unavailable — fallback to title-only */ }
            }
        }
    }
    fun dismissCreateItem() {
        newDialog()
        _state.value = _state.value.copy(
            createItemForCollection = null,
            newItemTitle = "",
            newItemSubtitle = "",
            newItemAttrs = emptyMap(),
        )
    }
    fun setNewItemTitle(v: String) { _state.value = _state.value.copy(newItemTitle = v) }
    fun setNewItemSubtitle(v: String) { _state.value = _state.value.copy(newItemSubtitle = v) }
    fun setAttrValue(key: String, value: String) {
        _state.value = _state.value.copy(newItemAttrs = _state.value.newItemAttrs + (key to value))
    }
    fun createItem() {
        val coll = _state.value.createItemForCollection ?: return
        val title = _state.value.newItemTitle.trim()
        if (title.isEmpty()) return
        val slug = coll.default_category_slug
            ?: _state.value.presets.firstOrNull()?.slug
            ?: "general"
        val templates = _state.value.templatesByCollection[coll.id] ?: emptyList()
        val activeTemplate = templates.find { it.category_slug == slug }
        // Build typed attrs: convert number/boolean from string state
        val rawAttrs = _state.value.newItemAttrs
        val typedAttrs: Map<String, Any?> = if (activeTemplate != null) {
            rawAttrs.entries
                .filter { (_, v) -> v.isNotBlank() }
                .associate { (key, value) ->
                    val fieldType = activeTemplate.fields.find { it.key == key }?.type ?: "text"
                    val typed: Any? = when (fieldType) {
                        "number" -> value.toDoubleOrNull() ?: value
                        "boolean" -> value == "true"
                        else -> value
                    }
                    key to typed
                }
        } else emptyMap()
        val subtitle = _state.value.newItemSubtitle.trim().ifEmpty { null }
        save(done = ::dismissCreateItem) {
            itemsRepo.create(
                collectionId = coll.id,
                categorySlug = slug,
                title = title,
                subtitle = subtitle,
                attrs = typedAttrs,
                templateId = activeTemplate?.id,
            )
        }
    }

    // ---- View mode ----
    fun toggleViewMode() {
        val next = if (_state.value.viewMode == ViewMode.LIST) ViewMode.GRID else ViewMode.LIST
        _state.value = _state.value.copy(viewMode = next)
    }

    // ---- Image-decoded barcode ----
    /** Looks up [code] and opens the create-item dialog for [coll], pre-filling the title. */
    fun onBarcodeForCollection(coll: CollectionDto, code: String) {
        viewModelScope.launch {
            val title = try {
                api.barcodeLookup(BarcodeLookupRequest(code)).candidates.firstOrNull()?.title
            } catch (_: Throwable) { null }
            _state.value = _state.value.copy(
                createItemForCollection = coll,
                newItemTitle = title.orEmpty(),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectionsTabsScreen(
    onItemEdit: (String) -> Unit = {},
    onNavigateToScanner: () -> Unit = {},
    onNavigateToChores: (collectionId: String, collectionName: String) -> Unit = { _, _ -> },
    onSwipeLeft: () -> Unit = {},
    onSwipeRight: () -> Unit = {},
    vm: CollectionsTabsViewModel = hiltViewModel(),
) {
    val s by vm.state.collectAsState()
    val scope = rememberCoroutineScope()
    val dragThresholdPx = with(LocalDensity.current) { 80.dp.toPx() }

    // Page 0 = "All", pages 1..N = individual collections.
    val pagerState = rememberPagerState(pageCount = { s.collections.size + 1 })
    val isAllPage = pagerState.currentPage == 0
    val currentColl = if (isAllPage) null else s.collections.getOrNull(pagerState.currentPage - 1)

    // ML Kit barcode decoder for the photo-as-barcode picker. Closed in onDispose.
    val context = LocalContext.current
    val imageScanner = remember {
        BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder()
                .setBarcodeFormats(
                    Barcode.FORMAT_EAN_13,
                    Barcode.FORMAT_EAN_8,
                    Barcode.FORMAT_UPC_A,
                    Barcode.FORMAT_UPC_E,
                    Barcode.FORMAT_CODE_128,
                    Barcode.FORMAT_QR_CODE,
                )
                .build(),
        )
    }
    DisposableEffect(Unit) { onDispose { imageScanner.close() } }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val coll = currentColl ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            val image = InputImage.fromFilePath(context, uri)
            imageScanner.process(image)
                .addOnSuccessListener { results ->
                    val code = results.firstOrNull { !it.rawValue.isNullOrBlank() }?.rawValue
                    if (!code.isNullOrBlank()) vm.onBarcodeForCollection(coll, code)
                    else vm.showCreateItem(coll)
                }
                .addOnFailureListener { vm.showCreateItem(coll) }
        } catch (_: Throwable) {
            vm.showCreateItem(coll)
        }
    }

    // Going back to the overview asks for changes made elsewhere. The first time,
    // the view model is already doing that.
    var firstVisit by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(isAllPage) {
        if (isAllPage && !firstVisit) vm.refresh()
        firstVisit = false
    }

    val snackbarHostState = remember { SnackbarHostState() }
    val errorText = s.error?.takeIf { !s.inputDialogOpen }?.changeText()
    LaunchedEffect(errorText) {
        if (errorText != null) {
            snackbarHostState.showSnackbar(errorText)
            vm.clearError()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            var tabsAccum by remember { mutableFloatStateOf(0f) }
            Box(
                Modifier.pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragEnd = { tabsAccum = 0f },
                        onDragCancel = { tabsAccum = 0f },
                        onHorizontalDrag = { _, amount ->
                            tabsAccum += amount
                            if (tabsAccum < -dragThresholdPx) { tabsAccum = 0f; onSwipeLeft() }
                            else if (tabsAccum > dragThresholdPx) { tabsAccum = 0f; onSwipeRight() }
                        },
                    )
                }
            ) {
                TopAppBar(
                    title = {
                        Text(if (isAllPage) stringResource(R.string.collections)
                             else currentColl?.name ?: stringResource(R.string.collections))
                    },
                    actions = {
                        currentColl?.let { coll ->
                            IconButton(onClick = { onNavigateToChores(coll.id, coll.name) }) {
                                Icon(
                                    Icons.Default.AssignmentTurnedIn,
                                    contentDescription = stringResource(R.string.chores),
                                )
                            }
                            // The server lets only the owner do either of these.
                            if (coll.my_role == "owner") {
                                IconButton(onClick = { vm.startEditCollection(coll) }) {
                                    Icon(
                                        Icons.Default.Edit,
                                        contentDescription = stringResource(R.string.cd_edit_collection),
                                    )
                                }
                                IconButton(onClick = { vm.confirmDeleteCollection(coll) }) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = stringResource(R.string.cd_delete_collection),
                                    )
                                }
                            }
                        }
                        IconButton(onClick = vm::toggleViewMode) {
                            Icon(
                                if (s.viewMode == ViewMode.LIST) Icons.Default.GridView
                                else Icons.AutoMirrored.Filled.ViewList,
                                contentDescription = stringResource(
                                    if (s.viewMode == ViewMode.LIST) R.string.cd_grid_view
                                    else R.string.cd_list_view,
                                ),
                            )
                        }
                    },
                )
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            OfflineBanner()
            ScrollableTabRow(
                selectedTabIndex = pagerState.currentPage.coerceAtMost(s.collections.size),
                edgePadding = 0.dp,
            ) {
                Tab(
                    selected = pagerState.currentPage == 0,
                    onClick = { scope.launch { pagerState.animateScrollToPage(0) } },
                    text = { Text(stringResource(R.string.tab_all)) },
                )
                s.collections.forEachIndexed { index, c ->
                    Tab(
                        selected = pagerState.currentPage == index + 1,
                        onClick = { scope.launch { pagerState.animateScrollToPage(index + 1) } },
                        text = { Text(c.name) },
                    )
                }
                // "+ New collection" placed right after the last tab
                Box(modifier = Modifier.height(48.dp), contentAlignment = Alignment.Center) {
                    IconButton(onClick = vm::openWizard) {
                        Icon(Icons.Default.Add, contentDescription = stringResource(R.string.cd_new_collection))
                    }
                }
            }
            // PullToRefreshBox wraps the pager (not the other way around) so that the
            // vertical pull gesture is captured before HorizontalPager can intercept it.
            PullToRefreshBox(
                isRefreshing = s.refreshing,
                onRefresh = { vm.refresh(currentColl?.id) },
                modifier = Modifier.weight(1f),
            ) {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize(),
                    beyondViewportPageCount = 0,
                ) { page ->
                    if (page == 0) {
                        when {
                            s.loadError != null && s.collections.isEmpty() ->
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    LoadErrorMessage(s.loadError!!, onRetry = { vm.refresh() })
                                }
                            else -> LazyVerticalGrid(
                                columns = GridCells.Fixed(2),
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                gridItems(s.collections, key = { it.id }) { coll ->
                                    CollectionCard(
                                        collection = coll,
                                        itemCount = s.itemsByCollection[coll.id]?.size ?: 0,
                                        onClick = {
                                            val idx = s.collections.indexOfFirst { it.id == coll.id }
                                            if (idx >= 0) scope.launch { pagerState.animateScrollToPage(idx + 1) }
                                        },
                                    )
                                }
                                item {
                                    NewCollectionCard(onClick = vm::openWizard)
                                }
                            }
                        }
                    } else {
                        val coll = s.collections.getOrNull(page - 1) ?: return@HorizontalPager
                        val items = s.itemsByCollection[coll.id] ?: emptyList()
                        Column(Modifier.fillMaxSize()) {
                            // In-tab toolbar: scan, image, add item
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(onClick = onNavigateToScanner) {
                                    Icon(Icons.Default.QrCodeScanner, contentDescription = stringResource(R.string.cd_scan_barcode))
                                }
                                IconButton(onClick = { imagePicker.launch("image/*") }) {
                                    Icon(Icons.Default.Image, contentDescription = stringResource(R.string.cd_scan_barcode_image))
                                }
                                IconButton(onClick = { vm.showCreateItem(coll) }) {
                                    Icon(Icons.Default.Add, contentDescription = stringResource(R.string.cd_add_item))
                                }
                            }
                            // Always use a LazyColumn (even for empty/loading) so the outer
                            // PullToRefreshBox receives the nested-scroll pull gesture.
                            when {
                                s.refreshing && items.isEmpty() ->
                                    LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                                        item {
                                            Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                                                CircularProgressIndicator()
                                            }
                                        }
                                    }
                                items.isEmpty() -> LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                                    item {
                                        Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                                            s.loadError?.takeIf { coll.id !in s.loaded }?.let { error ->
                                                LoadErrorMessage(error, onRetry = { vm.refresh(coll.id) })
                                            } ?: Column(
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Text(stringResource(R.string.no_items))
                                                OutlinedButton(onClick = { vm.showCreateItem(coll) }) {
                                                    Text(stringResource(R.string.add_item))
                                                }
                                            }
                                        }
                                    }
                                }
                                else -> {
                                    val searchQuery = s.searchByCollection[coll.id].orEmpty()
                                    val displayItems = remember(items, searchQuery) {
                                        if (searchQuery.isBlank()) items
                                        else items.filter { it.title.contains(searchQuery, ignoreCase = true) }
                                    }
                                    if (s.viewMode == ViewMode.LIST) {
                                        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                                            item(key = "search") {
                                                SearchBar(searchQuery) { vm.setSearch(coll.id, it) }
                                            }
                                            if (displayItems.isEmpty()) {
                                                item(key = "no_results") { NoSearchResults() }
                                            } else {
                                                items(displayItems, key = { it.id }) { item ->
                                                    ItemRow(
                                                        item = item,
                                                        onClick = { onItemEdit(item.id) },
                                                        onEdit = { onItemEdit(item.id) },
                                                        onAddToList = { vm.confirmAddToList(item) },
                                                        onDelete = { vm.confirmDelete(item) },
                                                    )
                                                    HorizontalDivider()
                                                }
                                            }
                                        }
                                    } else {
                                        LazyVerticalGrid(
                                            columns = GridCells.Fixed(2),
                                            modifier = Modifier.weight(1f).fillMaxWidth(),
                                            contentPadding = PaddingValues(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            item(span = { GridItemSpan(maxLineSpan) }) {
                                                SearchBar(searchQuery) { vm.setSearch(coll.id, it) }
                                            }
                                            if (displayItems.isEmpty()) {
                                                item(span = { GridItemSpan(maxLineSpan) }) { NoSearchResults() }
                                            } else {
                                                gridItems(displayItems, key = { it.id }) { item ->
                                                    ItemCard(
                                                        item = item,
                                                        onClick = { onItemEdit(item.id) },
                                                        onEdit = { onItemEdit(item.id) },
                                                        onAddToList = { vm.confirmAddToList(item) },
                                                        onDelete = { vm.confirmDelete(item) },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        WizardDialogs(s, vm)
        ConfirmDeleteDialog(s, vm)
        ConfirmAddToListDialog(s, vm)
        EditCollectionDialog(s, vm)
        ConfirmDeleteCollectionDialog(s, vm)
        CreateItemDialog(s, vm)
    }
}

@Composable
private fun SearchBar(query: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onChange,
        placeholder = { Text(stringResource(R.string.search_items)) },
        singleLine = true,
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onChange("") }) {
                    Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.cd_clear_search))
                }
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

@Composable
private fun NoSearchResults() {
    Box(
        Modifier.fillMaxWidth().padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(stringResource(R.string.no_search_results))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ItemRow(
    item: ItemDto,
    onClick: () -> Unit,
    onEdit: () -> Unit = {},
    onAddToList: () -> Unit = {},
    onDelete: () -> Unit = {},
) {
    val brand = (item.attrs["brand"] as? String)?.takeIf { it.isNotBlank() }
    val category = item.category_slug?.takeIf { it.isNotBlank() }?.substringAfterLast('.')
    val secondaryParts = buildList {
        brand?.let { add(it) }
        category?.let { add(it) }
        item.subtitle?.takeIf { it.isNotBlank() }?.let { add(it) }
            ?: item.notes?.takeIf { it.isNotBlank() }?.let { add(it) }
    }
    val supporting: (@Composable () -> Unit)? = if (secondaryParts.isNotEmpty()) {
        { Text(secondaryParts.joinToString(" \u00b7 "), maxLines = 1) }
    } else null
    ListItem(
        headlineContent = { Text(item.title) },
        supportingContent = supporting,
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (item.quantity > 1) {
                    Text("\u00D7${item.quantity}", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.width(4.dp))
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = stringResource(R.string.cd_delete),
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
                IconButton(onClick = onEdit) {
                    Icon(
                        Icons.Default.Edit,
                        contentDescription = stringResource(R.string.edit),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                IconButton(onClick = onAddToList) {
                    Icon(
                        Icons.Default.ShoppingCart,
                        contentDescription = stringResource(R.string.cd_add_to_list),
                        tint = MaterialTheme.colorScheme.secondary,
                    )
                }
            }
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun WizardDialogs(s: CollectionsTabsUi, vm: CollectionsTabsViewModel) {
    if (s.wizardStep == WizardStep.PICK_PRESET) {
        AlertDialog(
            onDismissRequest = vm::closeWizard,
            title = { Text(stringResource(R.string.what_are_you_collecting)) },
            text = {
                val sorted = s.presets.sortedBy { it.name }
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.heightIn(max = 320.dp),
                ) {
                    items(sorted, key = { it.id }) { cat ->
                        OutlinedButton(
                            onClick = { vm.pickPreset(cat) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(cat.name) }
                    }
                    item {
                        OutlinedButton(
                            onClick = { vm.pickPreset(null) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.custom)) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = vm::closeWizard) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (s.wizardStep == WizardStep.CONFIRM) {
        AlertDialog(
            onDismissRequest = vm::closeWizard,
            title = { Text(stringResource(R.string.new_collection)) },
            text = {
                Column {
                    OutlinedTextField(
                        value = s.newName,
                        onValueChange = vm::setNewName,
                        label = { Text(stringResource(R.string.collection_name)) },
                        singleLine = true,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = s.newDescription,
                        onValueChange = vm::setNewDescription,
                        label = { Text(stringResource(R.string.collection_description_optional)) },
                        singleLine = true,
                    )
                    ChangeError(s.error)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = vm::create,
                    enabled = s.newName.isNotBlank() && !s.saving,
                ) { Text(stringResource(R.string.create)) }
            },
            dismissButton = { TextButton(onClick = vm::closeWizard) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun ConfirmDeleteDialog(s: CollectionsTabsUi, vm: CollectionsTabsViewModel) {
    val item = s.pendingDeleteItem ?: return
    AlertDialog(
        onDismissRequest = vm::cancelDelete,
        title = { Text(stringResource(R.string.delete)) },
        text = { Text(stringResource(R.string.delete_item_confirm, item.title)) },
        confirmButton = {
            TextButton(onClick = { vm.executeDelete(item) }) {
                Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = vm::cancelDelete) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ConfirmAddToListDialog(s: CollectionsTabsUi, vm: CollectionsTabsViewModel) {
    val item = s.pendingShoppingItem ?: return
    val list = s.lists?.listFor(item.collection_id)
    AlertDialog(
        onDismissRequest = vm::cancelAddToList,
        title = { Text(stringResource(R.string.cd_add_to_list)) },
        text = {
            Text(
                when {
                    s.lists == null -> stringResource(R.string.loading)
                    list == null -> stringResource(R.string.add_to_list_none)
                    else -> stringResource(R.string.add_to_list_confirm, item.title, list.label)
                }
            )
        },
        confirmButton = {
            if (list != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { vm.executeAddToList(item, list) }) {
                    Text(stringResource(R.string.copy))
                }
                TextButton(onClick = { vm.executeMoveToList(item) }) {
                    Text(stringResource(R.string.move))
                }
            }
        },
        dismissButton = { TextButton(onClick = vm::cancelAddToList) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun EditCollectionDialog(s: CollectionsTabsUi, vm: CollectionsTabsViewModel) {
    s.editingCollection ?: return
    AlertDialog(
        onDismissRequest = vm::cancelEditCollection,
        title = { Text(stringResource(R.string.edit_collection)) },
        text = {
            Column {
                OutlinedTextField(
                    value = s.editName,
                    onValueChange = vm::setEditName,
                    label = { Text(stringResource(R.string.collection_name)) },
                    singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = s.editDescription,
                    onValueChange = vm::setEditDescription,
                    label = { Text(stringResource(R.string.collection_description_optional)) },
                    singleLine = true,
                )
                ChangeError(s.error)
            }
        },
        confirmButton = {
            TextButton(onClick = vm::saveEditCollection, enabled = s.editName.isNotBlank() && !s.saving) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = vm::cancelEditCollection) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ConfirmDeleteCollectionDialog(s: CollectionsTabsUi, vm: CollectionsTabsViewModel) {
    val coll = s.pendingDeleteCollection ?: return
    val itemCount = (s.itemsByCollection[coll.id] ?: emptyList()).size
    AlertDialog(
        onDismissRequest = vm::cancelDeleteCollection,
        title = { Text(stringResource(R.string.cd_delete_collection)) },
        text = {
            Text(
                androidx.compose.ui.res.pluralStringResource(
                    R.plurals.delete_collection_confirm,
                    itemCount,
                    itemCount,
                )
            )
        },
        confirmButton = {
            TextButton(onClick = vm::executeDeleteCollection) {
                Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = vm::cancelDeleteCollection) { Text(stringResource(R.string.cancel)) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreateItemDialog(s: CollectionsTabsUi, vm: CollectionsTabsViewModel) {
    s.createItemForCollection ?: return
    val coll = s.createItemForCollection
    val slug = coll.default_category_slug ?: ""
    val templates = s.templatesByCollection[coll.id] ?: emptyList()
    val activeTemplate = templates.find { it.category_slug == slug }
    val templateFields = (activeTemplate?.fields ?: emptyList()).filter { it.type != "relation" }
    val dropdownExpanded = remember(activeTemplate?.id) { mutableStateMapOf<String, Boolean>() }

    AlertDialog(
        onDismissRequest = vm::dismissCreateItem,
        title = { Text(stringResource(R.string.add_item)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = s.newItemTitle,
                    onValueChange = vm::setNewItemTitle,
                    label = { Text(stringResource(R.string.title)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                val rootCat = slug.split('.').first()
                if (rootCat in setOf("music", "books", "movies", "games")) {
                    OutlinedTextField(
                        value = s.newItemSubtitle,
                        onValueChange = vm::setNewItemSubtitle,
                        label = { Text(stringResource(R.string.subtitle)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                templateFields.forEach { field ->
                    val label = field.label + if (field.required) " *" else ""
                    when (field.type) {
                        "boolean" -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Checkbox(
                                checked = s.newItemAttrs[field.key] == "true",
                                onCheckedChange = { checked ->
                                    vm.setAttrValue(field.key, if (checked) "true" else "false")
                                },
                            )
                            Text(label, style = MaterialTheme.typography.bodyMedium)
                        }
                        "select" -> {
                            val expanded = dropdownExpanded[field.key] ?: false
                            ExposedDropdownMenuBox(
                                expanded = expanded,
                                onExpandedChange = { dropdownExpanded[field.key] = it },
                            ) {
                                OutlinedTextField(
                                    value = s.newItemAttrs[field.key] ?: "",
                                    onValueChange = {},
                                    readOnly = true,
                                    label = { Text(label) },
                                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                                    modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
                                )
                                ExposedDropdownMenu(
                                    expanded = expanded,
                                    onDismissRequest = { dropdownExpanded[field.key] = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("—") },
                                        onClick = {
                                            vm.setAttrValue(field.key, "")
                                            dropdownExpanded[field.key] = false
                                        },
                                    )
                                    field.options?.forEach { opt ->
                                        DropdownMenuItem(
                                            text = { Text(opt) },
                                            onClick = {
                                                vm.setAttrValue(field.key, opt)
                                                dropdownExpanded[field.key] = false
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        else -> OutlinedTextField(
                            value = s.newItemAttrs[field.key] ?: "",
                            onValueChange = { vm.setAttrValue(field.key, it) },
                            label = { Text(label) },
                            singleLine = field.type != "multi_value",
                            keyboardOptions = if (field.type == "number")
                                KeyboardOptions(keyboardType = KeyboardType.Number)
                            else KeyboardOptions.Default,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                ChangeError(s.error)
            }
        },
        confirmButton = {
            TextButton(onClick = vm::createItem, enabled = s.newItemTitle.isNotBlank() && !s.saving) {
                Text(stringResource(R.string.create))
            }
        },
        dismissButton = { TextButton(onClick = vm::dismissCreateItem) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun CollectionCard(
    collection: CollectionDto,
    itemCount: Int,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(collection.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (collection.description != null) {
                Text(collection.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (itemCount > 0) {
                Text("$itemCount items", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun NewCollectionCard(onClick: () -> Unit) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Default.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.new_collection), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun ItemCard(
    item: ItemDto,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onAddToList: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    ) {
        Column(Modifier.padding(8.dp)) {
            val brand = (item.attrs["brand"] as? String)?.takeIf { it.isNotBlank() }
            val category = item.category_slug?.takeIf { it.isNotBlank() }?.substringAfterLast('.')
            val secondaryParts = buildList {
                brand?.let { add(it) }
                category?.let { add(it) }
            }
            if (secondaryParts.isNotEmpty()) {
                Text(
                    secondaryParts.joinToString(" \u00b7 "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                item.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.quantity > 1) {
                Text(
                    "\u00d7${item.quantity}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                IconButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.edit), tint = MaterialTheme.colorScheme.primary)
                }
                IconButton(onClick = onAddToList) {
                    Icon(Icons.Default.ShoppingCart, contentDescription = stringResource(R.string.cd_add_to_list), tint = MaterialTheme.colorScheme.secondary)
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.cd_delete), tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}
