package com.shoppi.scanner

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CameraAccessMappingTest {

    @Test
    fun `missing camera feature is unavailable regardless of permission and rationale`() {
        assertThat(
            resolveCameraAccessState(
                hasCameraFeature = false,
                hasPermission = true,
                shouldShowRationale = true,
            ),
        ).isEqualTo(CameraAccessState.UNAVAILABLE)
        assertThat(
            resolveCameraAccessState(
                hasCameraFeature = false,
                hasPermission = true,
                shouldShowRationale = false,
            ),
        ).isEqualTo(CameraAccessState.UNAVAILABLE)
        assertThat(
            resolveCameraAccessState(
                hasCameraFeature = false,
                hasPermission = false,
                shouldShowRationale = true,
            ),
        ).isEqualTo(CameraAccessState.UNAVAILABLE)
        assertThat(
            resolveCameraAccessState(
                hasCameraFeature = false,
                hasPermission = false,
                shouldShowRationale = false,
            ),
        ).isEqualTo(CameraAccessState.UNAVAILABLE)
    }

    @Test
    fun `held permission is granted regardless of rationale`() {
        assertThat(
            resolveCameraAccessState(
                hasCameraFeature = true,
                hasPermission = true,
                shouldShowRationale = true,
            ),
        ).isEqualTo(CameraAccessState.GRANTED)
        assertThat(
            resolveCameraAccessState(
                hasCameraFeature = true,
                hasPermission = true,
                shouldShowRationale = false,
            ),
        ).isEqualTo(CameraAccessState.GRANTED)
    }

    @Test
    fun `denied with rationale is soft denial`() {
        assertThat(
            resolveCameraAccessState(
                hasCameraFeature = true,
                hasPermission = false,
                shouldShowRationale = true,
            ),
        ).isEqualTo(CameraAccessState.DENIED_SOFT)
    }

    @Test
    fun `denied without rationale is not requested`() {
        assertThat(
            resolveCameraAccessState(
                hasCameraFeature = true,
                hasPermission = false,
                shouldShowRationale = false,
            ),
        ).isEqualTo(CameraAccessState.NOT_REQUESTED)
    }
}
