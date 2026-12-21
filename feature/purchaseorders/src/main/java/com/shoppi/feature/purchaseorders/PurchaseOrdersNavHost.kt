package com.shoppi.feature.purchaseorders

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.paging.compose.collectAsLazyPagingItems
import com.shoppi.data.catalog.CatalogRepository
import com.shoppi.data.clock.WallClock
import com.shoppi.data.party.PartyRepository
import com.shoppi.data.purchase.PurchaseOrderRepository
import com.shoppi.data.settings.CompanySettingsRepository
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.feature.purchaseorders.detail.PurchaseOrderDetailSheet
import com.shoppi.feature.purchaseorders.detail.PurchaseOrderDetailUiState
import com.shoppi.feature.purchaseorders.detail.PurchaseOrderDetailViewModel
import com.shoppi.feature.purchaseorders.document.PurchaseOrderDocumentViewModel
import com.shoppi.feature.purchaseorders.document.PurchaseOrderPreviewSheet
import com.shoppi.feature.purchaseorders.form.PurchaseOrderFormEvent
import com.shoppi.feature.purchaseorders.form.PurchaseOrderFormSheet
import com.shoppi.feature.purchaseorders.form.PurchaseOrderFormViewModel
import com.shoppi.feature.purchaseorders.list.PurchaseOrdersListScreen
import com.shoppi.feature.purchaseorders.list.PurchaseOrdersListViewModel
import com.shoppi.feature.purchaseorders.receive.ReceiveShipmentEvent
import com.shoppi.feature.purchaseorders.receive.ReceiveShipmentSheet
import com.shoppi.feature.purchaseorders.receive.ReceiveShipmentViewModel
import com.shoppi.model.auth.Role
import com.shoppi.model.catalog.CatalogFilters
import com.shoppi.model.catalog.CatalogSort
import com.shoppi.model.purchase.canReceivePurchaseOrder
import com.shoppi.scanner.BarcodeDetector
import com.shoppi.scanner.CameraAccessProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import com.shoppi.designsystem.theme.rememberShoppiNavTransitions

private const val PURCHASE_ORDERS_LIST_ROUTE = "list"

/** How long the host-level save toast stays up (detail/form precedent). */
private const val HOST_MESSAGE_VISIBLE_MILLIS = 4_000L

/**
 * Purchase-orders feature nav host (M16 Tasks 6-9 + 12, spec
 * sections 5/7): one `list` route with the detail sheet hosted
 * over it and the document preview sheet (Task 12) over the
 * detail. The list
 * ViewModel is created here for the host
 * lifetime, mirroring DaybookNavHost. [catalogRepository]
 * (Task 8 item picker / low-stock suggestions) and
 * [companySettingsRepository] (Task 12 document letterhead) are
 * threaded from the first shell wiring so later tasks only add
 * their sheets.
 *
 * A `?po=` deep-link [openRequest] is consumed exactly once per
 * (poId, nonce) via a remembered guard (ledgers precedent): the
 * resolved id is stored in [pendingDetailPoId] state and the
 * request is consumed via [onConsumeOpenRequest]. Row taps store
 * the same pending id. The detail sheet renders from that state
 * with one reusable [PurchaseOrderDetailViewModel] created here
 * (LedgersNavHost detail ownership: host-created keyed VM, load
 * triggered by effect), reloaded per open via a poId + open-tick
 * effect so no per-open VM accumulates in the activity store
 * (fix round 1). A successful cancel posts its message through
 * the detail state and refreshes the list here.
 *
 * The create/edit form (Task 8) is one reusable
 * [PurchaseOrderFormViewModel] for the host lifetime (web keeps
 * its sheet mounted; reseeding per open preserves the
 * rotate-only-after-success idempotency lifecycle — see the VM
 * KDoc). New PO seeds create; detail Edit closes the detail
 * first (web `handleEdit`) and seeds edit from the loaded
 * order. A saved form closes, refreshes the list, and posts
 * `"{poNumber} created|updated"` as a host-level bottom-overlay
 * snackbar — web post-create behavior is toast + close with the
 * list behind (no detail-open:
 * `PurchaseOrderFormSheet.tsx:98-106`, route `openCreate`), so
 * none is invented here.
 *
 * The receive sheet (Task 9) is one reusable
 * [ReceiveShipmentViewModel] for the host lifetime; the detail
 * Receive action double-gates `canManage &&
 * canReceivePurchaseOrder(status)` at open (fresh idempotency
 * key per open inside the VM, web `handleReceive` parity). A
 * successful receive closes the sheet, reloads the detail
 * with the success toast posted on the reloaded state (inside
 * the detail sheet window — a host snackbar would render
 * behind it), and refreshes the list.
 *
 * The document preview (Task 12) is one reusable
 * [PurchaseOrderDocumentViewModel] for the host lifetime; the
 * detail Print action (visible whenever the detail is loaded,
 * web parity) captures the poId synchronously and opens the
 * preview sheet over the detail — closing it returns to the
 * detail with its state intact.
 *
 * A null [role] (session still resolving) gates to a loading
 * surface, mirroring the ledgers host in MainActivity, and the
 * request is not consumed while gated.
 *
 * A dashboard-restock [createRequest] (M18 Task 5, spec 5.4) is
 * consumed the same way above the gate with its own consumed-key
 * set ("create#{nonce}"): the effect snapshots it into pending
 * state, and below the gate the form VM is seeded once (open
 * create, select supplier, fetch the item, add its line at the
 * snapshotted quantity) and the snapshot cleared.
 *
 * The supplier filter options are
 * [PartyRepository.observeSuppliers] filtered to active
 * suppliers, collected here and passed to the list screen.
 *
 * [barcodeDetector] / [cameraAccessProvider] are the M17
 * scanner test seams threaded to the form's item picker;
 * null (production) for the app shell.
 */
@Composable
fun PurchaseOrdersNavHost(
    purchaseOrderRepository: PurchaseOrderRepository,
    partyRepository: PartyRepository,
    catalogRepository: CatalogRepository,
    companySettingsRepository: CompanySettingsRepository,
    companyId: String,
    role: Role?,
    openRequest: PurchaseOrdersOpenRequest?,
    onConsumeOpenRequest: () -> Unit,
    createRequest: PurchaseOrderCreateRequest? = null,
    onConsumeCreateRequest: () -> Unit = {},
    canManagePurchaseOrders: Boolean,
    modifier: Modifier = Modifier,
    barcodeDetector: BarcodeDetector? = null,
    cameraAccessProvider: CameraAccessProvider? = null,
) {
    val navController = rememberNavController()

    val listViewModel: PurchaseOrdersListViewModel = viewModel(
        key = "purchase-orders-list-" + companyId,
        factory = viewModelFactory {
            initializer {
                PurchaseOrdersListViewModel(purchaseOrderRepository, companyId)
            }
        },
    )

    val allSuppliers by partyRepository.observeSuppliers(companyId)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val suppliers = remember(allSuppliers) {
        allSuppliers.filter { it.isActive }
    }

    // Detail target (Task 7 sheet renders from this state). The
    // open tick is a load-effect key (not a VM key — fix round 1):
    // every open (row tap or deep link) re-triggers load on the
    // one reusable detail VM exactly once.
    // Sheet visibility and the selected/document PO are saveable:
    // rotation/process death restores the detail and preview sheets
    // over the list instead of dropping the user's place (C10).
    var pendingDetailPoId by rememberSaveable { mutableStateOf<String?>(null) }
    var detailOpenTick by remember { mutableIntStateOf(0) }
    var pendingCreateRequest by remember {
        mutableStateOf<PurchaseOrderCreateRequest?>(null)
    }

    // Form sheet visibility + host-level save toast (Task 8).
    // Declared above the null-role gate with the other slots so
    // hook order stays unconditional across gate oscillation.
    var showForm by remember { mutableStateOf(false) }
    var showReceive by remember { mutableStateOf(false) }
    var showDocument by rememberSaveable { mutableStateOf(false) }
    // The PO captured on Print, saved so a recreated document VM can
    // reload the same preview after death (daybook recovery precedent).
    var documentPoId by rememberSaveable { mutableStateOf<String?>(null) }
    var formHostMessage by remember { mutableStateOf<Pair<Long, String>?>(null) }
    var formMessageSeq by remember { mutableLongStateOf(0L) }

    // Consumed-key guard (fix round 1, review Important 1): the
    // slot and its effect sit ABOVE the null-role gate below, so
    // hook order is unconditional and the slot survives role
    // oscillation across the gate (exactly-once is voided if the
    // slot were forgotten). The effect itself no-ops while gated
    // (the request stays unconsumed until the role arrives, then
    // applies exactly once; `role` is an effect key so the flip
    // to non-null relaunches it).
    val consumedOpenIds = remember { mutableSetOf<String>() }
    LaunchedEffect(openRequest?.poId, openRequest?.nonce, role) {
        if (role == null) return@LaunchedEffect
        val request = openRequest ?: return@LaunchedEffect
        val poId = request.poId.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val consumeKey = "detail#" + poId + "#" + request.nonce
        if (!consumedOpenIds.add(consumeKey)) return@LaunchedEffect
        pendingDetailPoId = poId
        detailOpenTick++
        onConsumeOpenRequest()
    }

    // Create-prefill consumption (M18 Task 5): own consumed-key
    // set in the same above-the-gate slot as detail. The effect
    // only snapshots the request; form seeding happens below
    // the gate once the form VM exists.
    val consumedCreateIds = remember { mutableSetOf<String>() }
    LaunchedEffect(
        createRequest?.supplierId,
        createRequest?.itemId,
        createRequest?.quantityMilli,
        createRequest?.nonce,
        role,
    ) {
        if (role == null) return@LaunchedEffect
        val request = createRequest ?: return@LaunchedEffect
        if (request.supplierId.isBlank() || request.itemId.isBlank()) {
            return@LaunchedEffect
        }
        val consumeKey = "create#" + request.nonce
        if (!consumedCreateIds.add(consumeKey)) return@LaunchedEffect
        pendingCreateRequest = request
        onConsumeCreateRequest()
    }

    // Null-role loading gate (ledgers host precedent): only the
    // UI branch is conditional now — every hook above runs
    // unconditionally on every composition.
    if (role == null) {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            ShoppiLoadingState(message = "Loading purchase orders…")
        }
        return
    }

    // One reusable form VM for the host lifetime (Task 8; web
    // sheet-stays-mounted parity — reseeding per open in the
    // handlers below, key rotated only after a successful
    // create inside the VM).
    val formViewModel: PurchaseOrderFormViewModel = viewModel(
        key = "purchase-order-form-" + companyId + "-" + role,
        factory = viewModelFactory {
            initializer {
                PurchaseOrderFormViewModel(
                    purchaseOrderRepository = purchaseOrderRepository,
                    partyRepository = partyRepository,
                    catalogRepository = catalogRepository,
                    companyId = companyId,
                    role = role,
                )
            }
        },
    )
    LaunchedEffect(formViewModel) {
        formViewModel.events.collect { event ->
            if (event is PurchaseOrderFormEvent.Close) {
                showForm = false
                listViewModel.refresh()
                val poNumber = event.poNumber
                if (poNumber != null) {
                    formMessageSeq++
                    formHostMessage = formMessageSeq to (
                        if (event.created) poNumber + " created"
                        else poNumber + " updated"
                        )
                }
            }
        }
    }

    // Dashboard-restock create prefill (M18 Task 5): seed the
    // reusable form VM once per pending snapshot, then clear it
    // so recomposition or VM recreation cannot re-add the line.
    // The item fetch goes through visibleItems (the form VM's
    // allCatalog fallback precedent in onAddLowStockItem):
    // CatalogRepository has no get-by-id. A missing item leaves
    // the form open with the supplier selected and no line.
    val pendingCreate = pendingCreateRequest
    if (pendingCreate != null) {
        LaunchedEffect(pendingCreate.nonce, formViewModel) {
            formViewModel.openCreate()
            showForm = true
            formViewModel.onSupplierSelected(pendingCreate.supplierId)
            val item = try {
                catalogRepository.visibleItems(
                    companyId,
                    "",
                    CatalogFilters(),
                    CatalogSort(),
                ).firstOrNull { it.id == pendingCreate.itemId }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (item != null) {
                formViewModel.onAddItem(item, pendingCreate.quantityMilli)
            }
            pendingCreateRequest = null
        }
    }

    // One reusable detail VM for the host lifetime (Task 7 fix
    // round 1, hoisted in Task 9 so the receive-close handler
    // can reload it with the success toast): keyed by company +
    // role + manage flag — this sheet lives outside the
    // NavGraph in the activity ViewModelStore, so per-open
    // tick/PO-keyed VMs would leak one retained VM+scope per
    // open. Freshness comes from re-running load per open
    // (effect keys: poId + open tick); load resets to Loading
    // and generation-guards stale results, so reuse across POs
    // is safe.
    val detailViewModel: PurchaseOrderDetailViewModel = viewModel(
        key = "purchase-order-detail-" + companyId + "-" + role +
            "-" + canManagePurchaseOrders,
        factory = viewModelFactory {
            initializer {
                PurchaseOrderDetailViewModel(
                    repository = purchaseOrderRepository,
                    companyId = companyId,
                    role = role,
                    canManagePurchaseOrders = canManagePurchaseOrders,
                )
            }
        },
    )

    // One reusable receive VM for the host lifetime (Task 9;
    // web keeps the sheet mounted and rotates the route-owned
    // key per open inside the VM). Close reloads the detail
    // with the success toast and refreshes the list; failure
    // Toasts stay inside the receive sheet.
    val receiveViewModel: ReceiveShipmentViewModel = viewModel(
        key = "purchase-order-receive-" + companyId + "-" + role,
        factory = viewModelFactory {
            initializer {
                ReceiveShipmentViewModel(
                    repository = purchaseOrderRepository,
                    companyId = companyId,
                    role = role,
                )
            }
        },
    )
    LaunchedEffect(receiveViewModel) {
        receiveViewModel.events.collect { event ->
            if (event is ReceiveShipmentEvent.Close) {
                showReceive = false
                detailViewModel.reloadWithMessage(event.toastMessage)
                listViewModel.refresh()
            }
        }
    }

    // One reusable document VM for the host lifetime (Task 12;
    // daybook preview precedent): Print captures the poId
    // synchronously into open() below; the sheet renders from
    // this VM's uiState and closes back to the detail.
    val documentViewModel: PurchaseOrderDocumentViewModel = viewModel(
        key = "purchase-order-document-" + companyId,
        factory = viewModelFactory {
            initializer {
                PurchaseOrderDocumentViewModel(
                    repository = purchaseOrderRepository,
                    companySettingsRepository = companySettingsRepository,
                    companyId = companyId,
                    clock = WallClock,
                )
            }
        },
    )

    // Process-death recovery (daybook precedent): the saved
    // showDocument + documentPoId survive while the document VM is
    // recreated idle. Reopen it from the saved id so Back/rotation
    // restores a loaded preview, never a stuck loading sheet. The
    // normal Print path opens synchronously (loading = true) before
    // showDocument flips, so this effect never double-loads.
    val documentState by documentViewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(showDocument, documentPoId, documentViewModel) {
        val poId = documentPoId ?: return@LaunchedEffect
        if (showDocument &&
            documentState.document == null &&
            documentState.plan == null &&
            !documentState.loading &&
            documentState.loadError == null
        ) {
            documentViewModel.open(poId)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        val transitions = rememberShoppiNavTransitions<NavBackStackEntry>()
        NavHost(
            navController = navController,
            startDestination = PURCHASE_ORDERS_LIST_ROUTE,
            modifier = Modifier.fillMaxSize(),
            enterTransition = transitions.enterTransition,
            exitTransition = transitions.exitTransition,
            popEnterTransition = transitions.popEnterTransition,
            popExitTransition = transitions.popExitTransition,
        ) {
            composable(PURCHASE_ORDERS_LIST_ROUTE) {
                val uiState by listViewModel.uiState.collectAsStateWithLifecycle()
                val pagingItems = listViewModel.pagingData.collectAsLazyPagingItems()
                PurchaseOrdersListScreen(
                    uiState = uiState,
                    pagingItems = pagingItems,
                    onFiltersChanged = listViewModel::onFiltersChanged,
                    onOpenPurchaseOrder = { poId ->
                        pendingDetailPoId = poId
                        detailOpenTick++
                    },
                    canManagePurchaseOrders = canManagePurchaseOrders,
                    suppliers = suppliers,
                    onCreatePurchaseOrder = {
                        formViewModel.openCreate()
                        showForm = true
                    },
                    // Pull-to-refresh republishes the query: a new
                    // Pager (list) AND a fresh summary load.
                    onRefresh = listViewModel::refresh,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // Detail sheet (Task 7) hosted over the list, rendering
        // from the hoisted reusable detail VM above; dismissing
        // clears the pending id.
        val detailPoId = pendingDetailPoId
        if (detailPoId != null) {
            LaunchedEffect(detailPoId, detailOpenTick, detailViewModel) {
                detailViewModel.load(detailPoId)
            }
            val detailState by detailViewModel.uiState.collectAsStateWithLifecycle()
            val detailMessage =
                (detailState as? PurchaseOrderDetailUiState.Loaded)?.message
            LaunchedEffect(detailMessage?.id) {
                if (detailMessage?.isCancelSuccess == true) {
                    listViewModel.refresh()
                }
            }
            PurchaseOrderDetailSheet(
                state = detailState,
                onDismiss = { pendingDetailPoId = null },
                onRetry = detailViewModel::retry,
                onOpenCancelConfirm = detailViewModel::openCancelConfirm,
                onDismissCancelConfirm = detailViewModel::dismissCancelConfirm,
                onConfirmCancel = detailViewModel::confirmCancel,
                onConsumeMessage = detailViewModel::consumeMessage,
                onEdit = { order ->
                    // Web handleEdit: close the detail first,
                    // then open the form seeded from it.
                    pendingDetailPoId = null
                    formViewModel.openEdit(order)
                    showForm = true
                },
                onReceive = { order ->
                    // Double-gate at open (detail state already
                    // gated the button): fresh key per open is
                    // minted inside the receive VM.
                    if (canManagePurchaseOrders &&
                        canReceivePurchaseOrder(order.status)
                    ) {
                        receiveViewModel.open(order)
                        showReceive = true
                    }
                },
                onPrint = { order ->
                    // Synchronous capture (M15 T10 ruling): the
                    // poId is handed to open() now; the fetch
                    // runs inside the VM's guarded try. Save the
                    // same id for process-death recovery.
                    documentPoId = order.id
                    documentViewModel.open(order.id)
                    showDocument = true
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Create/edit form sheet (Task 8) over the list/detail.
        // The VM collects its own Toast/SupplierCreated events
        // for the in-sheet snackbar; Close is handled above.
        if (showForm) {
            PurchaseOrderFormSheet(
                viewModel = formViewModel,
                onDismiss = { showForm = false },
                modifier = Modifier.fillMaxSize(),
                barcodeDetector = barcodeDetector,
                cameraAccessProvider = cameraAccessProvider,
            )
        }

        // Receive sheet (Task 9) over the detail sheet. The VM
        // collects its own failure Toasts for the in-sheet
        // snackbar; Close is handled above.
        if (showReceive) {
            ReceiveShipmentSheet(
                viewModel = receiveViewModel,
                onDismiss = { showReceive = false },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Document preview sheet (Task 12) over the detail
        // sheet; closing returns to the detail underneath.
        if (showDocument) {
            PurchaseOrderPreviewSheet(
                viewModel = documentViewModel,
                onDismiss = { showDocument = false },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Host-level save toast: a bottom overlay in this Box
        // (Task 7 clipped-toast lesson) — it sits under the form
        // sheet while that is open and shows over the list once
        // the form closes on save.
        val hostMessage = formHostMessage
        if (hostMessage != null) {
            LaunchedEffect(hostMessage.first) {
                delay(HOST_MESSAGE_VISIBLE_MILLIS)
                formHostMessage = null
            }
            ShoppiSnackbar(
                text = hostMessage.second,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(ShoppiSpacing.medium)
                    .testTag("purchaseOrdersSnackbar"),
            )
        }
    }
}
