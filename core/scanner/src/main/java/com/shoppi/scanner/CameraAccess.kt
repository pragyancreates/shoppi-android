package com.shoppi.scanner

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.lang.ref.WeakReference

enum class CameraAccessState { GRANTED, NOT_REQUESTED, DENIED_SOFT, DENIED_PERMANENT, UNAVAILABLE }

fun interface CameraAccessProvider {
    fun currentState(): CameraAccessState
}

/**
 * Pure camera-access mapping pinned by `CameraAccessMappingTest`:
 * no camera feature wins first, then held permission, then rationale.
 * [CameraAccessState.DENIED_PERMANENT] is never returned here (no
 * persisted asked-flag — sheets own that promotion; see provider KDoc).
 */
internal fun resolveCameraAccessState(
    hasCameraFeature: Boolean,
    hasPermission: Boolean,
    shouldShowRationale: Boolean,
): CameraAccessState = when {
    !hasCameraFeature -> CameraAccessState.UNAVAILABLE
    hasPermission -> CameraAccessState.GRANTED
    shouldShowRationale -> CameraAccessState.DENIED_SOFT
    else -> CameraAccessState.NOT_REQUESTED
}

/**
 * Sheets and dialogs receive a themed context wrapper, not the Activity.
 * Unwrap any ContextWrapper chain so permission rationale reads the real
 * Activity; a plain application context yields null.
 */
internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext?.findActivity()
    else -> null
}

/**
 * Resume refresh for a sheet-owned permission state. The provider cannot
 * express [CameraAccessState.DENIED_PERMANENT], so a fresh non-granted
 * read must not undo the sheet's own permanent-denial promotion, while a
 * grant seen on resume (e.g. after Settings) unblocks the sheet.
 */
internal fun refreshedPermissionState(
    current: CameraAccessState,
    fresh: CameraAccessState,
): CameraAccessState = when (fresh) {
    CameraAccessState.GRANTED -> CameraAccessState.GRANTED
    else -> if (current == CameraAccessState.DENIED_PERMANENT) {
        CameraAccessState.DENIED_PERMANENT
    } else {
        fresh
    }
}

/** A grant clears the mini-rationale state; every other read preserves it. */
internal fun refreshedRationaleDismissed(
    dismissed: Boolean,
    fresh: CameraAccessState,
): Boolean = if (fresh == CameraAccessState.GRANTED) false else dismissed

/**
 * Runtime camera-permission + hardware state.
 *
 * Mapping (finalized for Task 3 sheets, implemented by
 * [resolveCameraAccessState] and pinned by `CameraAccessMappingTest`):
 * - no `FEATURE_CAMERA_ANY` -> [CameraAccessState.UNAVAILABLE]
 * - permission held -> [CameraAccessState.GRANTED]
 * - denied but rationale can be shown -> [CameraAccessState.DENIED_SOFT]
 * - denied without rationale -> [CameraAccessState.NOT_REQUESTED]
 *
 * The last case is indistinguishable from a permanent denial without a
 * persisted asked-flag (out of scope here), so this provider never
 * returns [CameraAccessState.DENIED_PERMANENT] directly: sheets own that
 * transition — after their own permission request returns denied with no
 * rationale, they promote the state to DENIED_PERMANENT.
 *
 * Rationale needs an Activity, so [AndroidCameraAccessProvider] unwraps
 * `ContextWrapper` chains (Compose sheets/dialogs provide a
 * `ContextThemeWrapper`, not the Activity) via [findActivity]. Without
 * that unwrap the rationale reads as false after a first denial and the
 * sheet wrongly promotes to [CameraAccessState.DENIED_PERMANENT].
 */
class AndroidCameraAccessProvider(context: Context) : CameraAccessProvider {

    private val appContext: Context = context.applicationContext
    private val activityRef = WeakReference(context.findActivity())

    override fun currentState(): CameraAccessState {
        val hasCameraFeature = appContext.packageManager.hasSystemFeature(
            PackageManager.FEATURE_CAMERA_ANY,
        )
        val hasPermission = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        val shouldShowRationale = activityRef.get()?.let { activity ->
            ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)
        } ?: false
        return resolveCameraAccessState(
            hasCameraFeature = hasCameraFeature,
            hasPermission = hasPermission,
            shouldShowRationale = shouldShowRationale,
        )
    }
}
