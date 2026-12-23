package com.shoppi.scanner

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CameraFallbackTest {
    @Test fun frontOnlyAndBusyCameras() {
        val front = bindAvailableCamera { back ->
            if (back) throw IllegalArgumentException("no back camera")
            "front"
        }
        assertThat(front).isEqualTo("front")
        val busy = bindAvailableCamera<String> { throw IllegalStateException("busy") }
        assertThat(busy).isNull()
    }
}
