// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Verifies all 12 baseline tools retain backward-compatible names, required parameters, and timeouts,
 * and all 13 new enhanced Android tools are registered with clean Android-only descriptions.
 */
class GadgetToolsTest {
    companion object {
        val BASELINE_TOOLS = setOf(
            "camera.capture", "phone.screen", "phone.tap", "phone.type", "phone.key", "phone.swipe", "phone.open",
            "phone.home", "phone.back", "phone.run", "device.health", "device.guide",
        )

        val ENHANCED_TOOLS = setOf(
            "phone.wakelock", "phone.wake", "phone.notifications", "phone.input_state", "phone.clear_input",
            "phone.send_message", "phone.lock", "phone.ocr", "phone.save_image", "phone.upload_media",
            "phone.clipboard", "phone.open_page", "phone.logs",
        )

        private val BASELINE_REQUIRED_AND_TIMEOUT: Map<String, Pair<Map<String, String>, Int>> = mapOf(
            "camera.capture" to (emptyMap<String, String>() to 30000),
            "phone.screen" to (emptyMap<String, String>() to 30000),
            "phone.tap" to (emptyMap<String, String>() to 45000),
            "phone.type" to (mapOf("text" to "string") to 60000),
            "phone.key" to (mapOf("key" to "string") to 15000),
            "phone.swipe" to (emptyMap<String, String>() to 30000),
            "phone.open" to (mapOf("name" to "string") to 45000),
            "phone.home" to (emptyMap<String, String>() to 30000),
            "phone.back" to (emptyMap<String, String>() to 20000),
            "phone.run" to (mapOf("plan" to "string") to 120000),
            "device.health" to (emptyMap<String, String>() to 15000),
            "device.guide" to (emptyMap<String, String>() to 15000),
        )
    }

    private fun types(section: JsonObject?) =
        section.orEmpty().mapValues { it.value.jsonObject["type"]!!.jsonPrimitive.content }

    @Test
    fun baselineAndEnhancedToolsAreRegistered() {
        assertEquals(BASELINE_TOOLS + ENHANCED_TOOLS, GadgetTools.names)
        for ((name, spec) in BASELINE_REQUIRED_AND_TIMEOUT) {
            val tool = GadgetTools.commands[name]!!.jsonObject
            assertEquals(spec.first, types(tool["required"]?.jsonObject), "$name required")
            assertEquals(spec.second / 1000.0, GadgetTools.timeoutSeconds(name), "$name timeout")
            assertTrue(tool["description"]!!.jsonPrimitive.content.isNotBlank())
        }
        for (name in ENHANCED_TOOLS) {
            val tool = GadgetTools.commands[name]!!.jsonObject
            assertTrue(tool["description"]!!.jsonPrimitive.content.isNotBlank(), "$name description")
            assertTrue((GadgetTools.timeoutSeconds(name) ?: 0.0) >= 10.0, "$name timeout")
        }
        assertEquals(null, GadgetTools.timeoutSeconds("phone.unknown"))
    }

    @Test
    fun descriptionsSpeakOfAndroidNotIphoneMechanics() {
        val text = GadgetTools.commands.toString()
        for (ios in listOf("ESP32", "HID board", "Spotlight", "ScreenCaptureKit", "iPhone MuseDive", "OCR texts", "logical points")) {
            assertFalse(ios in text, "no '$ios' in the Android tool descriptions")
        }
        assertTrue("dp" in text)
        assertTrue("gadget-data/android-screen.jpg" in text)
    }

    @Test
    fun guideIsTheAndroidController() {
        val guide = DeviceGuide.text
        assertTrue(guide.startsWith("# MuseDive Android Controller\n"))
        for (ios in listOf("ESP32", "ScreenCaptureKit", "AssistiveTouch", "iPhone", "390 x 844")) assertFalse(ios in guide, ios)
        assertTrue("Observe -> Act -> Verify" in guide)
        assertTrue("lock screen" in guide)
    }
}
