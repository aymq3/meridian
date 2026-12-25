package com.meridian.watch

import com.meridian.watch.ble.FeatureSwitch
import com.meridian.watch.ui.device.WatchFeatureCategory
import org.junit.Assert.assertEquals
import org.junit.Test

class WatchFeatureCategoryTest {
    @Test
    fun everySwitchIsInExactlyOneCategory() {
        val listed = WatchFeatureCategory.entries.flatMap { it.features }
        assertEquals(FeatureSwitch.entries.sorted(), listed.sorted())
    }
}
