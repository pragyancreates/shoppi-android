package com.shoppi.app.shell

import androidx.lifecycle.SavedStateHandle
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.clock.WallClock
import com.shoppi.data.user.RolePermissions
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShellDestinationsTest {
 private val testDispatcher = StandardTestDispatcher()
 @Before fun setUp() { Dispatchers.setMain(testDispatcher) }
 @After fun tearDown() { Dispatchers.resetMain() }

 @Test fun sidebarRegistryMatchesWeb() {
  val expected = listOf(
   ShellDestination.Dashboard to ("Dashboard" to ShellNavGroup.OVERVIEW),
   ShellDestination.CreateInvoice to ("Create Invoice" to ShellNavGroup.BILLING_AND_ACCOUNTS),
   ShellDestination.Customers to ("Customers" to ShellNavGroup.BILLING_AND_ACCOUNTS),
   ShellDestination.Receipts to ("Receipts" to ShellNavGroup.BILLING_AND_ACCOUNTS),
   ShellDestination.Daybook to ("Daybook" to ShellNavGroup.BILLING_AND_ACCOUNTS),
   ShellDestination.Ledgers to ("Ledgers" to ShellNavGroup.BILLING_AND_ACCOUNTS),
   ShellDestination.StockCatalog to ("Stock Catalog" to ShellNavGroup.INVENTORY),
   ShellDestination.Analytics to ("Analytics" to ShellNavGroup.INVENTORY),
   ShellDestination.AiInsights to ("AI Insights" to ShellNavGroup.INVENTORY),
   ShellDestination.Suppliers to ("Suppliers" to ShellNavGroup.PROCUREMENT_AND_SUPPLIERS),
   ShellDestination.PurchaseOrders to ("Purchase Orders" to ShellNavGroup.PROCUREMENT_AND_SUPPLIERS),
   ShellDestination.TallyImport to ("Tally XML Import" to ShellNavGroup.MIGRATION_AND_ADMIN),
   ShellDestination.Settings to ("Settings" to ShellNavGroup.MIGRATION_AND_ADMIN))
  assertThat(ShellDestinations.sidebarDestinations).containsExactlyElementsIn(expected.map { it.first }).inOrder()
  expected.forEach { (d, lg) -> assertThat(d.label).isEqualTo(lg.first); assertThat(d.group).isEqualTo(lg.second) }
  // M13: Receipts is BILLING-gated (create permission), held by both roles.
  assertThat(ShellDestination.Receipts.requiredPermission).isEqualTo(Permission.BILLING)
  assertThat(ShellDestinations.visibleFor(Role.INVENTOR)).contains(ShellDestination.Receipts)
  // M19 (spec 5.1/B1): analytics destinations are VIEW_ANALYTICS-gated,
  // held by both shipped roles, sidebar-only (never bottom bar).
  assertThat(ShellDestination.Analytics.requiredPermission).isEqualTo(Permission.VIEW_ANALYTICS)
  assertThat(ShellDestination.AiInsights.requiredPermission).isEqualTo(Permission.VIEW_ANALYTICS)
  assertThat(ShellDestinations.visibleFor(Role.ADMIN)).contains(ShellDestination.Analytics); assertThat(ShellDestinations.visibleFor(Role.ADMIN)).contains(ShellDestination.AiInsights)
  assertThat(ShellDestinations.visibleFor(Role.INVENTOR)).contains(ShellDestination.Analytics); assertThat(ShellDestinations.visibleFor(Role.INVENTOR)).contains(ShellDestination.AiInsights)
  assertThat(ShellDestinations.bottomBarDestinations).doesNotContain(ShellDestination.Analytics)
  assertThat(ShellDestinations.bottomBarDestinations).doesNotContain(ShellDestination.AiInsights)
  assertThat(ShellNavGroup.OVERVIEW.label).isEqualTo("Overview")
  assertThat(ShellNavGroup.BILLING_AND_ACCOUNTS.label).isEqualTo("Billing & Accounts")
  assertThat(ShellNavGroup.PROCUREMENT_AND_SUPPLIERS.label).isEqualTo("Procurement & Suppliers")
  assertThat(ShellNavGroup.MIGRATION_AND_ADMIN.label).isEqualTo("Migration & Admin")
 }

 @Test fun fullRegistryAppendsTopBarDestinations() {
  // Task 12: New Item is no longer a destination (retired with its
  // placeholder); the shell routes it to Stock Catalog instead.
  assertThat(ShellDestinations.allDestinations).containsExactlyElementsIn(ShellDestinations.sidebarDestinations + listOf(ShellDestination.Search, ShellDestination.Notifications)).inOrder()
  assertThat(ShellDestination.Search.label).isEqualTo("Search")
  assertThat(ShellDestination.Notifications.label).isEqualTo("Notifications")
  assertThat(ShellDestination.Search.group).isNull()
  assertThat(ShellDestination.Notifications.group).isNull() }

 @Test fun bottomBarSubsetMatchesWebBottomNav() {
  assertThat(ShellDestinations.bottomBarDestinations).containsExactly(ShellDestination.Dashboard, ShellDestination.CreateInvoice, ShellDestination.StockCatalog, ShellDestination.Daybook).inOrder()
  assertThat(ShellDestinations.bottomBarDestinations.map { it.bottomBarLabel }).containsExactly("Dashboard", "Invoice", "Stock", "Daybook").inOrder() }

 @Test fun adminSeesSettingsAndTally() {
  assertThat(ShellDestination.Settings.requiredPermission).isEqualTo(Permission.MANAGE_SETTINGS)
  assertThat(ShellDestination.TallyImport.requiredPermission).isEqualTo(Permission.MANAGE_SETTINGS)
  assertThat(RolePermissions.allows(Role.ADMIN, requireNotNull(ShellDestination.Settings.requiredPermission))).isTrue()
  assertThat(RolePermissions.allows(Role.INVENTOR, requireNotNull(ShellDestination.Settings.requiredPermission))).isFalse()
  val visible = ShellDestinations.visibleFor(Role.ADMIN)
  assertThat(visible).containsExactlyElementsIn(ShellDestinations.sidebarDestinations).inOrder()
  val grouped = ShellDestinations.groupedVisibleFor(Role.ADMIN)
  assertThat(grouped.map { it.group }).containsExactly(ShellNavGroup.OVERVIEW, ShellNavGroup.BILLING_AND_ACCOUNTS, ShellNavGroup.INVENTORY, ShellNavGroup.PROCUREMENT_AND_SUPPLIERS, ShellNavGroup.MIGRATION_AND_ADMIN).inOrder() }

 @Test fun inventorSeesNeitherAndGroupOmitted() {
  val visible = ShellDestinations.visibleFor(Role.INVENTOR)
  assertThat(visible).doesNotContain(ShellDestination.Settings)
  assertThat(visible).doesNotContain(ShellDestination.TallyImport)
  val grouped = ShellDestinations.groupedVisibleFor(Role.INVENTOR)
  assertThat(grouped.map { it.group }).doesNotContain(ShellNavGroup.MIGRATION_AND_ADMIN)
  assertThat(grouped.flatMap { it.destinations }).containsExactlyElementsIn(visible).inOrder()
  assertThat(grouped.map { it.group }).containsExactly(ShellNavGroup.OVERVIEW, ShellNavGroup.BILLING_AND_ACCOUNTS, ShellNavGroup.INVENTORY, ShellNavGroup.PROCUREMENT_AND_SUPPLIERS).inOrder() }

 @Test fun nullRoleYieldsNoDestinations() {
  assertThat(ShellDestinations.visibleFor(null)).isEmpty()
  assertThat(ShellDestinations.groupedVisibleFor(null)).isEmpty() }

 @Test fun everyDestinationHasPlaceholderCopy() {
  ShellDestinations.allDestinations.forEach { assertThat(it.label).isNotEmpty(); assertThat(it.placeholderText).isNotEmpty() }
  // Task 12: catalog placeholder copy retired (real screen in prod).
  assertThat(ShellDestination.StockCatalog.placeholderText).contains("stock catalog items")
  assertThat(ShellDestination.StockCatalog.placeholderText).doesNotContain("arrive with") }

 @Test fun analyticsDestinationsSitInInventoryAfterStockCatalog() {
  val inventory = ShellDestinations.groupedVisibleFor(Role.INVENTOR).first { it.group == ShellNavGroup.INVENTORY }
  assertThat(inventory.destinations).containsExactly(ShellDestination.StockCatalog, ShellDestination.Analytics, ShellDestination.AiInsights).inOrder() }

 @Test fun catalogOpenRequestCategorySeedDefaultsNull() {
  assertThat(CatalogOpenRequest().categoryId).isNull()
  assertThat(CatalogOpenRequest(categoryId = "cat-1").categoryId).isEqualTo("cat-1") }

 @Test fun viewModelAdminExposesDestinations() = runTest(testDispatcher.scheduler) {
  val sm = SessionManager(WallClock); sm.unlock("user-admin")
  val vm = ShellViewModel(sessionManager = sm, loadRole = { Role.ADMIN }); advanceUntilIdle()
  val s = vm.uiState.value
  assertThat(s.currentUserName).isEqualTo("user-admin")
  assertThat(s.currentUserRole).isEqualTo(Role.ADMIN)
  assertThat(s.visibleDestinations).contains(ShellDestination.Settings)
  assertThat(s.visibleDestinations).contains(ShellDestination.TallyImport) }

 @Test fun viewModelInventorHidesAdminDestinations() = runTest(testDispatcher.scheduler) {
  val sm = SessionManager(WallClock); sm.unlock("user-inventor")
  val vm = ShellViewModel(sessionManager = sm, loadRole = { Role.INVENTOR }); advanceUntilIdle()
  assertThat(vm.uiState.value.currentUserRole).isEqualTo(Role.INVENTOR)
  assertThat(vm.uiState.value.visibleDestinations).doesNotContain(ShellDestination.Settings)
  assertThat(vm.uiState.value.visibleDestinations).doesNotContain(ShellDestination.TallyImport) }

 @Test fun viewModelNullRoleExposesNoDestinations() = runTest(testDispatcher.scheduler) {
  val sm = SessionManager(WallClock); sm.unlock("user-unknown")
  val vm = ShellViewModel(sessionManager = sm, loadRole = { null }); advanceUntilIdle()
  val s = vm.uiState.value
  assertThat(s.currentUserRole).isNull()
  assertThat(s.visibleDestinations).isEmpty()
  assertThat(s.groupedVisibleDestinations).isEmpty() }

 @Test fun viewModelLockedExposesNoDestinations() = runTest(testDispatcher.scheduler) {
  val sm = SessionManager(WallClock)
  val vm = ShellViewModel(sessionManager = sm, loadRole = { Role.ADMIN }); advanceUntilIdle()
  assertThat(vm.uiState.value.currentUserRole).isNull()
  assertThat(vm.uiState.value.visibleDestinations).isEmpty() }

 @Test fun sidebarTogglePersistsThroughSavedStateHandle() = runTest(testDispatcher.scheduler) {
  val handle = SavedStateHandle()
  val sm = SessionManager(WallClock); sm.unlock("user-admin")
  val first = ShellViewModel(sessionManager = sm, loadRole = { Role.ADMIN }, savedStateHandle = handle); advanceUntilIdle()
  assertThat(first.uiState.value.sidebarCollapsed).isFalse()
  first.onToggleSidebarCollapsed()
  assertThat(first.uiState.value.sidebarCollapsed).isTrue()
  val second = ShellViewModel(sessionManager = sm, loadRole = { Role.ADMIN }, savedStateHandle = handle); advanceUntilIdle()
  assertThat(second.uiState.value.sidebarCollapsed).isTrue() }

 @Test fun topBarTitleNeverLeaksGatedLabelBeforeLoadOrWithoutPermission() {
  // Finding 1 regression pin: a gated label must not surface as
  // the top-bar title while the role is still loading (null) or
  // when the loaded role lacks the permission; both fall back to
  // Dashboard, mirroring the blank-then-redirect gated routes.
  assertThat(shellTopBarTitle(ShellDestination.Settings, null)).isEqualTo("Dashboard")
  assertThat(shellTopBarTitle(ShellDestination.Settings, Role.INVENTOR)).isEqualTo("Dashboard")
  assertThat(shellTopBarTitle(ShellDestination.Settings, Role.ADMIN)).isEqualTo("Settings")
  assertThat(shellTopBarTitle(ShellDestination.StockCatalog, null)).isEqualTo("Dashboard")
  assertThat(shellTopBarTitle(ShellDestination.TallyImport, Role.INVENTOR)).isEqualTo("Dashboard") }

 @Test fun topBarTitleShowsPermittedAndOpenDestinations() {
  // Permission-null destinations keep their label even with no
  // role loaded yet; permitted gated destinations show theirs.
  assertThat(shellTopBarTitle(ShellDestination.Dashboard, null)).isEqualTo("Dashboard")
  assertThat(shellTopBarTitle(ShellDestination.Search, Role.INVENTOR)).isEqualTo("Search")
  assertThat(shellTopBarTitle(ShellDestination.StockCatalog, Role.INVENTOR)).isEqualTo("Stock Catalog")
  assertThat(shellTopBarTitle(ShellDestination.StockCatalog, Role.ADMIN)).isEqualTo("Stock Catalog") }

 @Test fun permissionGateHonorsRegistryPermission() {
  // Finding 2 regression pin, updated for Task 12: New Item is not
  // a destination any more. Its CREATE_ITEM gate now lives in
  // newItemVisibleFor (web create_item semantics). Both production
  // roles hold CREATE_ITEM; the null (loading) role hides it. The
  // predicate-seam checks pin the generic gate mechanics.
  assertThat(newItemVisibleFor(Role.ADMIN)).isTrue()
  assertThat(newItemVisibleFor(Role.INVENTOR)).isTrue()
  assertThat(newItemVisibleFor(null)).isFalse()
  assertThat(RolePermissions.allows(Role.ADMIN, Permission.CREATE_ITEM)).isTrue()
  assertThat(RolePermissions.allows(Role.INVENTOR, Permission.CREATE_ITEM)).isTrue()
  assertThat(ShellDestination.Dashboard.isPermittedFor { false }).isTrue()
  assertThat(ShellDestination.Settings.isPermittedFor(Role.ADMIN)).isTrue()
  assertThat(ShellDestination.Settings.isPermittedFor(Role.INVENTOR)).isFalse()
  assertThat(ShellDestination.Settings.isPermittedFor(null)).isFalse() }
}
