// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import gg.neighbor.musedive.core.link.MuseChatPush
import java.util.Base64
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class EnhancedFeaturesTest {
    private fun params(vararg pairs: Pair<String, Any>) = JsonObject(pairs.associate { (k, v) ->
        k to when (v) {
            is String -> JsonPrimitive(v)
            is Number -> JsonPrimitive(v)
            is Boolean -> JsonPrimitive(v)
            else -> error("unsupported")
        }
    })

    private fun JsonObject.ok() = this["ok"]!!.jsonPrimitive.boolean
    private fun JsonObject.payload() = this["payload"]!!.jsonObject
    private fun JsonObject.error() = this["error"]?.jsonPrimitive?.content

    @Test
    fun commandLockBlocksOthersAndPreemptsWithForce() = runTest {
        val clock = FakeClock()
        val phone = FakePhone(clock)
        val dispatcher = PhoneDispatcher(phone, clock)

        val acq = dispatcher.handle("phone.lock", params("action" to "acquire", "owner" to "patrol", "ttl_s" to 10))
        assertTrue(acq.ok())
        val token = acq.payload()["token"]!!.jsonPrimitive.content

        val denied = dispatcher.handle("phone.back", JsonObject(emptyMap()))
        assertFalse(denied.ok())
        assertTrue(denied.error()!!.contains("locked by patrol"))

        val allowed = dispatcher.handle("phone.back", params("lock_token" to token))
        assertTrue(allowed.ok())

        val forced = dispatcher.handle("phone.lock", params("action" to "acquire", "owner" to "manual", "force" to true))
        assertTrue(forced.ok())
        assertEquals("patrol", forced.payload()["preempted_owner"]!!.jsonPrimitive.content)

        // Advance clock past TTL expiry.
        clock.now += 40_000L
        assertTrue(dispatcher.handle("phone.back", JsonObject(emptyMap())).ok())
    }

    @Test
    fun notificationStoreDedupsFiltersAndParsesWeChatGroup() {
        val store = NotificationStore(nowWallMs = { 10_000L })
        val (sender, body, isGroup) = NotificationStore.parseWeChatMessage("家人群", "[3条] 张三: 晚上吃饭吗")
        assertEquals("张三", sender)
        assertEquals("晚上吃饭吗", body)
        assertTrue(isGroup)

        val n1 = store.record("k1", NotificationStore.PKG_WECHAT, "微信", "家人群", sender, "家人群", body, true, 10_000L)
        assertNotNull(n1)
        val dup = store.record("k1", NotificationStore.PKG_WECHAT, "微信", "家人群", sender, "家人群", body, true, 12_000L)
        assertEquals(null, dup)
        store.record("k2", NotificationStore.PKG_DOUYIN, "抖音", "李四", "李四", "李四", "点个赞", false, 15_000L)

        assertEquals(1, store.query("wechat").size)
        assertEquals(1, store.query("douyin").size)
        assertEquals(2, store.query("all").size)
        assertEquals("家人群", store.findLatestByChat("家人", "wechat")?.conversation)

        val pushMsg = MuseChatPush.formatNotifications(listOf(n1))
        assertTrue(pushMsg.contains("家人群") && pushMsg.contains("张三") && pushMsg.contains("晚上吃饭吗"))
        val wire = MuseChatPush.buildBody(UUID.randomUUID(), "node-1", pushMsg).decodeToString()
        assertTrue(wire.contains("\"output_modality\":\"text\"") && wire.contains("\"device\":\"mcu-wearable\""))
    }

    @Test
    fun inputStateClearAndSendMessagePreventDraftCollision() = runTest {
        val clock = FakeClock()
        val phone = FakePhone(clock)
        phone.field = TextField("旧草稿", 3, 3)
        val dispatcher = PhoneDispatcher(phone, clock)

        val state = dispatcher.handle("phone.input_state", JsonObject(emptyMap()))
        assertTrue(state.ok())
        assertEquals("旧草稿", state.payload()["text"]!!.jsonPrimitive.content)
        assertFalse(state.payload()["is_empty"]!!.jsonPrimitive.boolean)

        val sent = dispatcher.handle("phone.send_message", params("text" to "你好世界", "clear_before" to true, "verify" to true))
        assertTrue(sent.ok(), sent.toString())
        assertTrue(sent.payload()["had_draft_before"]!!.jsonPrimitive.boolean)
        assertEquals("旧草稿", sent.payload()["previous_draft"]!!.jsonPrimitive.content)
        assertEquals(true, sent.payload()["cleared_before"]!!.jsonPrimitive.boolean)
        assertEquals(1, phone.enterSent)
    }

    @Test
    fun screenDiffOnlyAndUnchangedSkipImagePayload() = runTest {
        val clock = FakeClock()
        val phone = FakePhone(clock)
        phone.shooter = { _, _ -> Screenshot.Unchanged(0.0) }
        val dispatcher = PhoneDispatcher(phone, clock)
        val r = dispatcher.handle("phone.screen", params("diff_only" to true))
        assertTrue(r.ok())
        assertEquals(true, r.payload()["unchanged"]!!.jsonPrimitive.boolean)
        assertFalse("data_base64" in r.payload())
    }

    @Test
    fun fileTransferBufferAssemblesChunksInOrder() {
        val clock = FakeClock()
        val buf = FileTransferBuffer(clock)
        val r1 = buf.putChunk("t1", 1, 2, byteArrayOf(3, 4), "a.jpg", "image/jpeg")
        assertTrue(r1 is FileTransferBuffer.Result.Incomplete)
        val r2 = buf.putChunk("t1", 0, 2, byteArrayOf(1, 2), "a.jpg", "image/jpeg")
        assertTrue(r2 is FileTransferBuffer.Result.Complete)
        assertEquals(listOf<Byte>(1, 2, 3, 4), r2.bytes.toList())
        assertEquals("a.jpg", r2.filename)
    }

    @Test
    fun operationLogRecordsAndRedactsSecrets() = runTest {
        val clock = FakeClock()
        val phone = FakePhone(clock)
        val dispatcher = PhoneDispatcher(phone, clock)

        val b64 = Base64.getEncoder().encodeToString(ByteArray(120) { 1 })
        dispatcher.handle("phone.save_image", params("data_base64" to b64, "filename" to "avatar.jpg"))
        dispatcher.handle("phone.tap", params("x" to 100, "y" to 200))

        val logs = dispatcher.handle("phone.logs", params("limit" to 10))
        assertTrue(logs.ok())
        val entries = logs.payload()["entries"]!!.jsonArray
        assertTrue(entries.size >= 2)
        val serialized = entries.toString()
        assertFalse(serialized.contains(b64))
        assertTrue(serialized.contains("tap (100, 200)"))
        assertEquals(1, dispatcher.handle("phone.logs", params("command" to "tap")).payload()["count"]!!.jsonPrimitive.int)

        val cleared = dispatcher.handle("phone.logs", params("action" to "clear"))
        assertTrue(cleared.ok())
        assertEquals(0, dispatcher.handle("phone.logs", JsonObject(emptyMap())).payload()["count"]!!.jsonPrimitive.int)
    }
}
