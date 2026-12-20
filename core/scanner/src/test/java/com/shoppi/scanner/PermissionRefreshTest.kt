package com.shoppi.scanner

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * JVM pins for the resume refresh the scanner sheets perform (S9). The
 * provider cannot express DENIED_PERMANENT (sheets own that promotion), so
 * a fresh provider read must unblock a sheet whose permission was granted
 * in Settings without letting a non-granted read undo the sheet's own
 * permanent-denial promotion.
 */
class PermissionRefreshTest {

    @Test
    fun `grant seen on resume unblocks a permanently denied sheet`() {
        assertThat(
            refreshedPermissionState(
                current = CameraAccessState.DENIED_PERMANENT,
                fresh = CameraAccessState.GRANTED,
            ),
        ).isEqualTo(CameraAccessState.GRANTED)
    }

    @Test
    fun `permanent denial survives a non-granted provider read on resume`() {
        listOf(
            CameraAccessState.NOT_REQUESTED,
            CameraAccessState.DENIED_SOFT,
            CameraAccessState.UNAVAILABLE,
        ).forEach { fresh ->
            assertThat(
                refreshedPermissionState(
                    current = CameraAccessState.DENIED_PERMANENT,
                    fresh = fresh,
                ),
            ).isEqualTo(CameraAccessState.DENIED_PERMANENT)
        }
    }

    @Test
    fun `non permanent sheet state follows the fresh provider read`() {
        assertThat(
            refreshedPermissionState(
                current = CameraAccessState.DENIED_SOFT,
                fresh = CameraAccessState.GRANTED,
            ),
        ).isEqualTo(CameraAccessState.GRANTED)
        assertThat(
            refreshedPermissionState(
                current = CameraAccessState.GRANTED,
                fresh = CameraAccessState.NOT_REQUESTED,
            ),
        ).isEqualTo(CameraAccessState.NOT_REQUESTED)
        assertThat(
            refreshedPermissionState(
                current = CameraAccessState.NOT_REQUESTED,
                fresh = CameraAccessState.DENIED_SOFT,
            ),
        ).isEqualTo(CameraAccessState.DENIED_SOFT)
    }

    @Test
    fun `rationale dismissal clears only when the fresh read is granted`() {
        assertThat(
            refreshedRationaleDismissed(dismissed = true, fresh = CameraAccessState.GRANTED),
        ).isFalse()
        listOf(
            CameraAccessState.NOT_REQUESTED,
            CameraAccessState.DENIED_SOFT,
            CameraAccessState.DENIED_PERMANENT,
            CameraAccessState.UNAVAILABLE,
        ).forEach { fresh ->
            assertThat(
                refreshedRationaleDismissed(dismissed = true, fresh = fresh),
            ).isTrue()
        }
        assertThat(
            refreshedRationaleDismissed(dismissed = false, fresh = CameraAccessState.GRANTED),
        ).isFalse()
    }
}
