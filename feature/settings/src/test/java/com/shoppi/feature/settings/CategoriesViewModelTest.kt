package com.shoppi.feature.settings

import androidx.lifecycle.SavedStateHandle
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.clock.Clock
import com.shoppi.data.settings.CategoryFailure
import com.shoppi.data.settings.CategoryResult
import com.shoppi.data.settings.CategoryWithCount
import com.shoppi.data.settings.SettingsResult
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.model.auth.Role
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * Categories section ViewModel tests (M7 T4, web CategoryManager.tsx parity):
 * list reflects the repository flow; blank/duplicate names surface the web
 * messages verbatim and keep the editor open; a valid save closes the editor
 * and the flow-driven list updates; delete confirmation calls the repository
 * exactly once and cancelling calls nothing. Restricted (non-admin) sessions
 * never touch the category seams, mirroring the ShopOwner guard.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CategoriesViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private lateinit var sessionManager: SessionManager
    private lateinit var fake: FakeCategories
    private val entityFlow = MutableStateFlow<CompanyEntity?>(sampleEntity())

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        sessionManager = SessionManager(object : Clock {
            override fun nowMillis(): Long = 0L
        })
        fake = FakeCategories()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newViewModel(
        role: Role? = Role.ADMIN,
        companyId: String? = "company-1",
    ): SettingsViewModel = SettingsViewModel(
        sessionManager = sessionManager,
        loadCompanyId = { companyId },
        loadRole = { role },
        observeCompany = { entityFlow },
        saveShopOwner = { id, _ -> SettingsResult.Success(id) },
        observeCategories = { id ->
            fake.observeCalls += 1
            fake.lastObserveCompanyId = id
            fake.flow
        },
        createCategory = { id, name ->
            fake.createCalls += 1
            fake.lastCreateCompanyId = id
            fake.lastCreateName = name
            val result = fake.createResult
            if (result is CategoryResult.Success) {
                fake.flow.value = fake.flow.value + CategoryWithCount(
                    category = sampleCategory(result.categoryId, name.trim(), id),
                    itemCount = 0,
                )
            }
            result
        },
        renameCategory = { id, categoryId, name ->
            fake.renameCalls += 1
            fake.lastRenameCompanyId = id
            fake.lastRenameCategoryId = categoryId
            fake.lastRenameName = name
            val result = fake.renameResult
            if (result is CategoryResult.Success) {
                fake.flow.value = fake.flow.value.map { existing ->
                    if (existing.category.id == categoryId) {
                        existing.copy(category = existing.category.copy(name = name.trim()))
                    } else {
                        existing
                    }
                }
            }
            result
        },
        deleteCategory = { id, categoryId ->
            fake.deleteCalls += 1
            fake.lastDeleteCompanyId = id
            fake.lastDeleteCategoryId = categoryId
            val result = fake.deleteResult
            if (result is CategoryResult.Success) {
                fake.flow.value = fake.flow.value.filter { it.category.id != categoryId }
            }
            result
        },
        savedStateHandle = SavedStateHandle(),
    )

    private fun unlockAdmin() {
        sessionManager.unlock("admin-1")
    }

    @Test
    fun `category list reflects repository flow for session company`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        assertThat(vm.uiState.value.access).isEqualTo(SettingsAccess.Ready)
        assertThat(fake.observeCalls).isEqualTo(1)
        assertThat(fake.lastObserveCompanyId).isEqualTo("company-1")
        assertThat(vm.uiState.value.categories).isEmpty()

        val tools = CategoryWithCount(sampleCategory("cat-1", "Tools"), itemCount = 0)
        val food = CategoryWithCount(sampleCategory("cat-2", "Food"), itemCount = 0)
        fake.flow.value = listOf(tools, food)
        advanceUntilIdle()

        assertThat(vm.uiState.value.categories).containsExactly(tools, food).inOrder()
    }

    @Test
    fun `restricted session never observes or mutates categories`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel(role = Role.INVENTOR)
        advanceUntilIdle()

        assertThat(vm.uiState.value.access).isEqualTo(SettingsAccess.Restricted)
        assertThat(fake.observeCalls).isEqualTo(0)

        vm.onEvent(SettingsEvent.CategoryAddPressed)
        vm.onEvent(SettingsEvent.CategoryNameChanged("Tools"))
        vm.onEvent(SettingsEvent.CategorySavePressed)
        vm.onEvent(SettingsEvent.CategoryDeleteConfirmed)
        advanceUntilIdle()

        assertThat(vm.uiState.value.categoryEditor).isNull()
        assertThat(fake.createCalls).isEqualTo(0)
        assertThat(fake.renameCalls).isEqualTo(0)
        assertThat(fake.deleteCalls).isEqualTo(0)
    }

    @Test
    fun `blank create surfaces web message and keeps editor open`() = runTest(dispatcher) {
        fake.createResult = CategoryResult.Failure(
            reason = CategoryFailure.VALIDATION,
            message = "Name is required",
        )
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.CategoryAddPressed)
        assertThat(vm.uiState.value.categoryEditor).isNotNull()
        assertThat(vm.uiState.value.categoryEditor?.editingCategoryId).isNull()

        vm.onEvent(SettingsEvent.CategorySavePressed)
        advanceUntilIdle()

        assertThat(fake.createCalls).isEqualTo(1)
        assertThat(fake.lastCreateCompanyId).isEqualTo("company-1")
        val editor = vm.uiState.value.categoryEditor
        assertThat(editor).isNotNull()
        assertThat(editor?.error).isEqualTo("Name is required")
        assertThat(editor?.saving).isFalse()
    }

    @Test
    fun `duplicate create surfaces web message and keeps editor open`() = runTest(dispatcher) {
        fake.createResult = CategoryResult.Failure(
            reason = CategoryFailure.DUPLICATE_NAME,
            message = "Category already exists",
        )
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.CategoryAddPressed)
        vm.onEvent(SettingsEvent.CategoryNameChanged("tools"))
        vm.onEvent(SettingsEvent.CategorySavePressed)
        advanceUntilIdle()

        assertThat(fake.createCalls).isEqualTo(1)
        assertThat(fake.lastCreateName).isEqualTo("tools")
        val editor = vm.uiState.value.categoryEditor
        assertThat(editor).isNotNull()
        assertThat(editor?.error).isEqualTo("Category already exists")
    }

    @Test
    fun `name change clears editor error`() = runTest(dispatcher) {
        fake.createResult = CategoryResult.Failure(
            reason = CategoryFailure.VALIDATION,
            message = "Name is required",
        )
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.CategoryAddPressed)
        vm.onEvent(SettingsEvent.CategorySavePressed)
        advanceUntilIdle()
        assertThat(vm.uiState.value.categoryEditor?.error).isEqualTo("Name is required")

        vm.onEvent(SettingsEvent.CategoryNameChanged("Tools"))
        val editor = vm.uiState.value.categoryEditor
        assertThat(editor?.draftName).isEqualTo("Tools")
        assertThat(editor?.error).isNull()
    }

    @Test
    fun `valid create closes editor and list shows new category`() = runTest(dispatcher) {
        fake.createResult = CategoryResult.Success("cat-new")
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.CategoryAddPressed)
        vm.onEvent(SettingsEvent.CategoryNameChanged("  Tools  "))
        vm.onEvent(SettingsEvent.CategorySavePressed)
        advanceUntilIdle()

        assertThat(fake.createCalls).isEqualTo(1)
        assertThat(vm.uiState.value.categoryEditor).isNull()
        assertThat(vm.uiState.value.categories.map { it.category.name })
            .containsExactly("Tools")
        assertThat(vm.uiState.value.categories.single().itemCount).isEqualTo(0)
    }

    @Test
    fun `edit then valid rename closes editor and updates list`() = runTest(dispatcher) {
        fake.flow.value = listOf(CategoryWithCount(sampleCategory("cat-1", "Tools"), 0))
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.CategoryEditPressed("cat-1"))
        val editing = vm.uiState.value.categoryEditor
        assertThat(editing?.editingCategoryId).isEqualTo("cat-1")
        assertThat(editing?.draftName).isEqualTo("Tools")

        vm.onEvent(SettingsEvent.CategoryNameChanged("Hardware"))
        vm.onEvent(SettingsEvent.CategorySavePressed)
        advanceUntilIdle()

        assertThat(fake.renameCalls).isEqualTo(1)
        assertThat(fake.lastRenameCompanyId).isEqualTo("company-1")
        assertThat(fake.lastRenameCategoryId).isEqualTo("cat-1")
        assertThat(fake.createCalls).isEqualTo(0)
        assertThat(vm.uiState.value.categoryEditor).isNull()
        assertThat(vm.uiState.value.categories.map { it.category.name })
            .containsExactly("Hardware")
    }

    @Test
    fun `duplicate rename surfaces web message and keeps editor open`() = runTest(dispatcher) {
        fake.flow.value = listOf(
            CategoryWithCount(sampleCategory("cat-1", "Tools"), 0),
            CategoryWithCount(sampleCategory("cat-2", "Food"), 0),
        )
        fake.renameResult = CategoryResult.Failure(
            reason = CategoryFailure.DUPLICATE_NAME,
            message = "Category already exists",
        )
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.CategoryEditPressed("cat-2"))
        vm.onEvent(SettingsEvent.CategoryNameChanged("tools"))
        vm.onEvent(SettingsEvent.CategorySavePressed)
        advanceUntilIdle()

        assertThat(fake.renameCalls).isEqualTo(1)
        val editor = vm.uiState.value.categoryEditor
        assertThat(editor).isNotNull()
        assertThat(editor?.editingCategoryId).isEqualTo("cat-2")
        assertThat(editor?.error).isEqualTo("Category already exists")
    }

    @Test
    fun `editor dismiss makes no repository call`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.CategoryAddPressed)
        vm.onEvent(SettingsEvent.CategoryNameChanged("Tools"))
        vm.onEvent(SettingsEvent.CategoryEditorDismissed)
        advanceUntilIdle()

        assertThat(vm.uiState.value.categoryEditor).isNull()
        assertThat(fake.createCalls).isEqualTo(0)
        assertThat(fake.renameCalls).isEqualTo(0)
    }

    @Test
    fun `delete cancel makes no call and confirm deletes exactly once`() = runTest(dispatcher) {
        fake.flow.value = listOf(
            CategoryWithCount(sampleCategory("cat-1", "Tools"), 0),
            CategoryWithCount(sampleCategory("cat-2", "Food"), 0),
        )
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.CategoryDeletePressed("cat-1"))
        assertThat(vm.uiState.value.categoryDeleteTarget?.category?.id).isEqualTo("cat-1")

        vm.onEvent(SettingsEvent.CategoryDeleteDismissed)
        advanceUntilIdle()
        assertThat(vm.uiState.value.categoryDeleteTarget).isNull()
        assertThat(fake.deleteCalls).isEqualTo(0)

        vm.onEvent(SettingsEvent.CategoryDeletePressed("cat-1"))
        vm.onEvent(SettingsEvent.CategoryDeleteConfirmed)
        advanceUntilIdle()

        assertThat(fake.deleteCalls).isEqualTo(1)
        assertThat(fake.lastDeleteCompanyId).isEqualTo("company-1")
        assertThat(fake.lastDeleteCategoryId).isEqualTo("cat-1")
        assertThat(vm.uiState.value.categoryDeleteTarget).isNull()
        assertThat(vm.uiState.value.categories.map { it.category.id })
            .containsExactly("cat-2")
    }

    private class FakeCategories {
        var observeCalls = 0
        var lastObserveCompanyId: String? = null
        var createCalls = 0
        var lastCreateCompanyId: String? = null
        var lastCreateName: String? = null
        var createResult: CategoryResult = CategoryResult.Success("cat-new")
        var renameCalls = 0
        var lastRenameCompanyId: String? = null
        var lastRenameCategoryId: String? = null
        var lastRenameName: String? = null
        var renameResult: CategoryResult = CategoryResult.Success("cat-1")
        var deleteCalls = 0
        var lastDeleteCompanyId: String? = null
        var lastDeleteCategoryId: String? = null
        var deleteResult: CategoryResult = CategoryResult.Success("cat-1")
        val flow = MutableStateFlow<List<CategoryWithCount>>(emptyList())
    }

    private companion object {
        fun sampleCategory(
            id: String,
            name: String,
            companyId: String = "company-1",
        ): CategoryEntity = CategoryEntity(
            id = id,
            companyId = companyId,
            name = name,
            slug = null,
            createdAt = 100L,
            updatedAt = 200L,
            rowVersion = 1L,
            deletedAt = null,
        )

        fun sampleEntity(): CompanyEntity = CompanyEntity(
            id = "company-1",
            name = "M/S MAHANTA ELECTRONICS & APPLIANCES",
            gstin = null,
            phone = null,
            email = null,
            addressLine1 = null,
            addressLine2 = null,
            city = null,
            state = null,
            stateCode = null,
            pincode = null,
            invoicePrefix = "MEA",
            bankName = null,
            bankAccountHolder = null,
            bankAccountNumber = null,
            bankBranch = null,
            bankIfsc = null,
            shopType = "mixed",
            onboardingCompletedAt = 1L,
            cloudCompanyId = null,
            createdAt = 100L,
            updatedAt = 200L,
            rowVersion = 1L,
            deletedAt = null,
        )
    }
}
