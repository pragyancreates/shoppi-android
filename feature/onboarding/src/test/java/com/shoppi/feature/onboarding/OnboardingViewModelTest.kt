package com.shoppi.feature.onboarding

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.account.CreateAccountFailure
import com.shoppi.data.onboarding.FinishOnboardingResult
import com.shoppi.data.onboarding.OnboardingDraft
import com.shoppi.model.gst.ShopType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private lateinit var store: FakeDraftStore
    private lateinit var finish: FakeFinish
    private lateinit var viewModel: OnboardingViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        store = FakeDraftStore()
        finish = FakeFinish()
        viewModel = OnboardingViewModel(
            loadDraft = store::load,
            saveDraft = store::save,
            clearDraft = store::clear,
            finish = finish::finish,
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `draft is restored on init and step stays Welcome`() = runTest(dispatcher) {
        store.draft = sampleDraft()
        val vm = newViewModel()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.step).isEqualTo(OnboardingStep.Welcome)
        assertThat(state.companyName).isEqualTo("Acme Store")
        assertThat(state.gstin).isEqualTo("18ABCDE1235B1Z6")
        assertThat(state.phone).isEqualTo("+91 98765 43210")
        assertThat(state.email).isEqualTo("store@example.com")
        assertThat(state.addressLine1).isEqualTo("Line 1")
        assertThat(state.addressLine2).isEmpty()
        assertThat(state.city).isEqualTo("Guwahati")
        assertThat(state.state).isEqualTo("Assam")
        assertThat(state.stateCode).isEqualTo("18")
        assertThat(state.pincode).isEqualTo("781001")
        assertThat(state.invoicePrefix).isEqualTo("INV")
        assertThat(state.shopType).isEqualTo(ShopType.GROCERY)
        assertThat(state.adminDisplayName).isEqualTo("Alice Admin")
        assertThat(state.adminUsername).isEqualTo("alice")
        assertThat(state.adminEmail).isEqualTo("alice@example.com")
        // Password is never part of a draft, so it always restores empty.
        assertThat(state.adminPassword).isEmpty()
        assertThat(state.adminPasswordConfirm).isEmpty()
    }

    @Test
    fun `store validation blocks blank name and bad GSTIN`() = runTest(dispatcher) {
        advanceUntilIdle()
        viewModel.onEvent(OnboardingEvent.ContinuePressed)
        assertThat(viewModel.uiState.value.step).isEqualTo(OnboardingStep.StoreDetails)

        viewModel.onEvent(storeDetailsEvent(name = "  ", gstin = "not-a-gstin"))
        viewModel.onEvent(OnboardingEvent.ContinuePressed)

        val state = viewModel.uiState.value
        assertThat(state.step).isEqualTo(OnboardingStep.StoreDetails)
        assertThat(state.fieldErrors["companyName"]).isEqualTo("Store Name is required.")
        assertThat(state.fieldErrors["gstin"])
            .isEqualTo("Enter a 15-character GSTIN or leave it blank.")
    }

    @Test
    fun `store validation blocks long name, bad phone, email, pincode and long prefix`() =
        runTest(dispatcher) {
            advanceUntilIdle()
            viewModel.onEvent(OnboardingEvent.ContinuePressed)
            viewModel.onEvent(
                storeDetailsEvent(
                    name = "x".repeat(121),
                    phone = "abc",
                    email = "not-an-email",
                    pincode = "123",
                    invoicePrefix = "TOOLONG7",
                ),
            )
            viewModel.onEvent(OnboardingEvent.ContinuePressed)

            val errors = viewModel.uiState.value.fieldErrors
            assertThat(viewModel.uiState.value.step).isEqualTo(OnboardingStep.StoreDetails)
            assertThat(errors["companyName"])
                .isEqualTo("Store Name must be 120 characters or fewer.")
            assertThat(errors["phone"])
                .isEqualTo("Enter a valid phone number or leave it blank.")
            assertThat(errors["email"])
                .isEqualTo("Enter a valid e-mail address or leave it blank.")
            assertThat(errors["pincode"])
                .isEqualTo("Enter a 6-digit pincode or leave it blank.")
            assertThat(errors["invoicePrefix"]).isEqualTo("Use at most 6 letters or digits.")
        }

    @Test
    fun `pattern-valid GSTIN with a wrong check digit passes store validation`() =
        runTest(dispatcher) {
            // company-details.ts validation is pattern-only (no checksum):
            // 18ALHPM3704B1Z0 matches the pattern, so Continue must advance
            // even though its mod-36 check digit is wrong.
            advanceUntilIdle()
            viewModel.onEvent(OnboardingEvent.ContinuePressed)
            viewModel.onEvent(storeDetailsEvent(gstin = "18ALHPM3704B1Z0"))
            viewModel.onEvent(OnboardingEvent.ContinuePressed)

            assertThat(viewModel.uiState.value.step).isEqualTo(OnboardingStep.AdminAccount)
            assertThat(viewModel.uiState.value.fieldErrors).isEmpty()
        }

    @Test
    fun `typed canonical state name canonicalizes its state code`() = runTest(dispatcher) {
        advanceUntilIdle()
        viewModel.onEvent(
            storeDetailsEvent(name = "Acme", state = "assam", stateCode = ""),
        )
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.stateCode).isEqualTo("18")
        assertThat(store.saved.last().state).isEqualTo("assam")
        assertThat(store.saved.last().stateCode).isEqualTo("18")
    }

    @Test
    fun `admin validation blocks bad email, short password and mismatch`() = runTest(dispatcher) {
        driveToAdminAccount()
        viewModel.onEvent(
            OnboardingEvent.AdminAccountChanged(
                displayName = "Alice Admin",
                username = "alice",
                email = "not-an-email",
                password = "short",
                confirmPassword = "different",
            ),
        )
        advanceUntilIdle()
        viewModel.onEvent(OnboardingEvent.ContinuePressed)

        val state = viewModel.uiState.value
        assertThat(state.step).isEqualTo(OnboardingStep.AdminAccount)
        assertThat(state.fieldErrors["adminEmail"]).isEqualTo("Enter a valid e-mail address.")
        assertThat(state.fieldErrors["adminPassword"])
            .isEqualTo("Password must be at least 8 characters.")
        assertThat(state.fieldErrors["adminPasswordConfirm"])
            .isEqualTo("Passwords do not match.")
    }

    @Test
    fun `admin validation blocks blank display name, username and email`() = runTest(dispatcher) {
        driveToAdminAccount()
        viewModel.onEvent(
            OnboardingEvent.AdminAccountChanged(
                displayName = "",
                username = "",
                email = "",
                password = "password1",
                confirmPassword = "password1",
            ),
        )
        viewModel.onEvent(OnboardingEvent.ContinuePressed)

        val errors = viewModel.uiState.value.fieldErrors
        assertThat(viewModel.uiState.value.step).isEqualTo(OnboardingStep.AdminAccount)
        assertThat(errors["adminDisplayName"]).isEqualTo("Display name is required.")
        assertThat(errors["adminUsername"]).isEqualTo("Username is required.")
        assertThat(errors["adminEmail"]).isEqualTo("E-mail is required.")
    }

    @Test
    fun `continue and back navigate through every step`() = runTest(dispatcher) {
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.step).isEqualTo(OnboardingStep.Welcome)

        viewModel.onEvent(OnboardingEvent.ContinuePressed)
        assertThat(viewModel.uiState.value.step).isEqualTo(OnboardingStep.StoreDetails)

        viewModel.onEvent(storeDetailsEvent())
        viewModel.onEvent(OnboardingEvent.ContinuePressed)
        assertThat(viewModel.uiState.value.step).isEqualTo(OnboardingStep.AdminAccount)

        viewModel.onEvent(OnboardingEvent.BackPressed)
        assertThat(viewModel.uiState.value.step).isEqualTo(OnboardingStep.StoreDetails)

        viewModel.onEvent(OnboardingEvent.ContinuePressed)
        viewModel.onEvent(adminEvent())
        viewModel.onEvent(OnboardingEvent.ContinuePressed)
        assertThat(viewModel.uiState.value.step).isEqualTo(OnboardingStep.ProductTypes)

        viewModel.onEvent(OnboardingEvent.ShopTypeSelected(ShopType.PHARMACY))
        viewModel.onEvent(OnboardingEvent.ContinuePressed)
        assertThat(viewModel.uiState.value.step).isEqualTo(OnboardingStep.Review)
        assertThat(viewModel.uiState.value.shopType).isEqualTo(ShopType.PHARMACY)

        viewModel.onEvent(OnboardingEvent.BackPressed)
        assertThat(viewModel.uiState.value.step).isEqualTo(OnboardingStep.ProductTypes)
        viewModel.onEvent(OnboardingEvent.BackPressed)
        assertThat(viewModel.uiState.value.step).isEqualTo(OnboardingStep.AdminAccount)
        viewModel.onEvent(OnboardingEvent.BackPressed)
        assertThat(viewModel.uiState.value.step).isEqualTo(OnboardingStep.StoreDetails)
        viewModel.onEvent(OnboardingEvent.BackPressed)
        assertThat(viewModel.uiState.value.step).isEqualTo(OnboardingStep.Welcome)
        // Back on Welcome is a no-op.
        viewModel.onEvent(OnboardingEvent.BackPressed)
        assertThat(viewModel.uiState.value.step).isEqualTo(OnboardingStep.Welcome)
    }

    @Test
    fun `saveDraft is called on field changes without password material`() = runTest(dispatcher) {
        advanceUntilIdle()
        viewModel.onEvent(OnboardingEvent.ContinuePressed)
        viewModel.onEvent(storeDetailsEvent())
        advanceUntilIdle()
        assertThat(store.saved).isNotEmpty()
        assertThat(store.saved.last().companyName).isEqualTo("Acme Store")
        assertThat(store.saved.last().gstin).isEqualTo("18ABCDE1235B1Z6")

        viewModel.onEvent(OnboardingEvent.ContinuePressed)
        viewModel.onEvent(adminEvent(password = "secret-password"))
        advanceUntilIdle()

        val savedDraft = store.saved.last()
        assertThat(savedDraft.adminDisplayName).isEqualTo("Alice Admin")
        assertThat(savedDraft.adminUsername).isEqualTo("alice")
        assertThat(savedDraft.adminEmail).isEqualTo("alice@example.com")
        // OnboardingDraft has no password field at all; the password lives
        // only in UiState and must not reach saveDraft or finish here.
        assertThat(finish.callCount).isEqualTo(0)
        assertThat(viewModel.uiState.value.adminPassword).isEqualTo("secret-password")
    }

    @Test
    fun `blank optionals become null and blank prefix becomes INV in the saved draft`() =
        runTest(dispatcher) {
            advanceUntilIdle()
            viewModel.onEvent(
                storeDetailsEvent(
                    name = "Acme",
                    gstin = "",
                    phone = "",
                    email = "",
                    addressLine1 = "",
                    addressLine2 = "",
                    city = "",
                    state = "",
                    stateCode = "",
                    pincode = "",
                    invoicePrefix = "",
                ),
            )
            advanceUntilIdle()

            val savedDraft = store.saved.last()
            assertThat(savedDraft.companyName).isEqualTo("Acme")
            assertThat(savedDraft.gstin).isNull()
            assertThat(savedDraft.phone).isNull()
            assertThat(savedDraft.email).isNull()
            assertThat(savedDraft.addressLine1).isNull()
            assertThat(savedDraft.addressLine2).isNull()
            assertThat(savedDraft.city).isNull()
            assertThat(savedDraft.state).isNull()
            assertThat(savedDraft.stateCode).isNull()
            assertThat(savedDraft.pincode).isNull()
            assertThat(savedDraft.invoicePrefix).isEqualTo("INV")
        }

    @Test
    fun `finish success moves to Done, records user id and wipes the password array`() =
        runTest(dispatcher) {
            finish.result = FinishOnboardingResult.Success(companyId = "company-1", userId = "user-1")
            driveToReview()
            viewModel.onEvent(OnboardingEvent.FinishPressed)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertThat(state.step).isEqualTo(OnboardingStep.Done)
            assertThat(state.finishedUserId).isEqualTo("user-1")
            assertThat(state.loading).isFalse()
            assertThat(state.finishError).isNull()
            assertThat(state.adminPassword).isEmpty()
            assertThat(finish.callCount).isEqualTo(1)
            assertThat(finish.lastDraft?.companyName).isEqualTo("Acme Store")
            assertThat(finish.lastDraft?.shopType).isEqualTo(ShopType.PHARMACY)
            assertThat(finish.lastPassword).isEqualTo("password1")
            // The CharArray handed to finish must be wiped by the ViewModel.
            assertThat(finish.capturedPasswordArray).isNotNull()
            assertThat(finish.capturedPasswordArray?.all { it == '\u0000' }).isTrue()
        }

    @Test
    fun `finish duplicate failure stays on Review with the error`() = runTest(dispatcher) {
        finish.result = FinishOnboardingResult.Failure(
            reason = CreateAccountFailure.DUPLICATE_USERNAME,
            message = "That username is already taken.",
        )
        driveToReview()
        viewModel.onEvent(OnboardingEvent.FinishPressed)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.step).isEqualTo(OnboardingStep.Review)
        assertThat(state.finishError).isEqualTo("That username is already taken.")
        assertThat(state.loading).isFalse()
        assertThat(state.finishedUserId).isNull()
        assertThat(finish.capturedPasswordArray?.all { it == '\u0000' }).isTrue()
    }

    @Test
    fun `started after edits does not overwrite state from the draft`() = runTest(dispatcher) {
        store.draft = sampleDraft()
        advanceUntilIdle()
        viewModel.onEvent(storeDetailsEvent(name = "Edited Store"))
        advanceUntilIdle()

        viewModel.onEvent(OnboardingEvent.Started)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.companyName).isEqualTo("Edited Store")
    }

    @Test
    fun `edits made before deferred draft load completes survive the load`() = runTest(dispatcher) {
        val gate = CompletableDeferred<OnboardingDraft?>()
        val vm = OnboardingViewModel(
            loadDraft = { gate.await() },
            saveDraft = store::save,
            clearDraft = store::clear,
            finish = finish::finish,
        )
        // The init load is now suspended on the gate, as with a slow
        // first database open. A fast user sends Started, advances, and
        // edits store and admin fields before the loader returns.
        vm.onEvent(OnboardingEvent.Started)
        vm.onEvent(OnboardingEvent.ContinuePressed)
        vm.onEvent(storeDetailsEvent(name = "Edited Store", gstin = ""))
        vm.onEvent(adminEvent(displayName = "Edited Admin"))
        advanceUntilIdle()
        assertThat(vm.uiState.value.companyName).isEqualTo("Edited Store")

        gate.complete(sampleDraft())
        advanceUntilIdle()

        // The late-returning (stale) draft must not revert the edits:
        // the in-memory edits, already persisted via saveDraft, win.
        val state = vm.uiState.value
        assertThat(state.step).isEqualTo(OnboardingStep.StoreDetails)
        assertThat(state.companyName).isEqualTo("Edited Store")
        assertThat(state.gstin).isEmpty()
        assertThat(state.adminDisplayName).isEqualTo("Edited Admin")
        assertThat(store.saved.last().companyName).isEqualTo("Edited Store")
    }

    private fun newViewModel(): OnboardingViewModel = OnboardingViewModel(
        loadDraft = store::load,
        saveDraft = store::save,
        clearDraft = store::clear,
        finish = finish::finish,
    )

    private fun TestScope.driveToAdminAccount() {
        advanceUntilIdle()
        viewModel.onEvent(OnboardingEvent.ContinuePressed)
        viewModel.onEvent(storeDetailsEvent())
        viewModel.onEvent(OnboardingEvent.ContinuePressed)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.step).isEqualTo(OnboardingStep.AdminAccount)
    }

    private fun TestScope.driveToReview() {
        advanceUntilIdle()
        viewModel.onEvent(OnboardingEvent.ContinuePressed)
        viewModel.onEvent(storeDetailsEvent())
        viewModel.onEvent(OnboardingEvent.ContinuePressed)
        viewModel.onEvent(adminEvent())
        viewModel.onEvent(OnboardingEvent.ContinuePressed)
        viewModel.onEvent(OnboardingEvent.ShopTypeSelected(ShopType.PHARMACY))
        viewModel.onEvent(OnboardingEvent.ContinuePressed)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.step).isEqualTo(OnboardingStep.Review)
    }

    private fun storeDetailsEvent(
        name: String = "Acme Store",
        gstin: String = "18ABCDE1235B1Z6",
        phone: String = "+91 98765 43210",
        email: String = "store@example.com",
        addressLine1: String = "Line 1",
        addressLine2: String = "",
        city: String = "Guwahati",
        state: String = "Assam",
        stateCode: String = "18",
        pincode: String = "781001",
        invoicePrefix: String = "INV",
    ) = OnboardingEvent.StoreDetailsChanged(
        name = name,
        gstin = gstin,
        phone = phone,
        email = email,
        addressLine1 = addressLine1,
        addressLine2 = addressLine2,
        city = city,
        state = state,
        stateCode = stateCode,
        pincode = pincode,
        invoicePrefix = invoicePrefix,
    )

    private fun adminEvent(
        displayName: String = "Alice Admin",
        username: String = "alice",
        email: String = "alice@example.com",
        password: String = "password1",
        confirmPassword: String = "password1",
    ) = OnboardingEvent.AdminAccountChanged(
        displayName = displayName,
        username = username,
        email = email,
        password = password,
        confirmPassword = confirmPassword,
    )

    private fun sampleDraft() = OnboardingDraft(
        companyName = "Acme Store",
        gstin = "18ABCDE1235B1Z6",
        phone = "+91 98765 43210",
        email = "store@example.com",
        addressLine1 = "Line 1",
        addressLine2 = null,
        city = "Guwahati",
        state = "Assam",
        stateCode = "18",
        pincode = "781001",
        invoicePrefix = "INV",
        shopType = ShopType.GROCERY,
        adminDisplayName = "Alice Admin",
        adminUsername = "alice",
        adminEmail = "alice@example.com",
    )

    private class FakeDraftStore {
        var draft: OnboardingDraft? = null
        val saved = mutableListOf<OnboardingDraft>()

        suspend fun load(): OnboardingDraft? = draft

        suspend fun save(draft: OnboardingDraft) {
            saved += draft
            this.draft = draft
        }

        suspend fun clear() {
            draft = null
        }
    }

    private class FakeFinish {
        var result: FinishOnboardingResult =
            FinishOnboardingResult.Success(companyId = "company-1", userId = "user-1")
        var callCount: Int = 0
        var lastDraft: OnboardingDraft? = null
        var lastPassword: String? = null
        var capturedPasswordArray: CharArray? = null

        suspend fun finish(draft: OnboardingDraft, password: CharArray): FinishOnboardingResult {
            callCount++
            lastDraft = draft
            capturedPasswordArray = password
            lastPassword = String(password)
            return result
        }
    }
}
