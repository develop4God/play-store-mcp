package io.devexpert.tools

import io.devexpert.playstore.CatalogQueries
import io.devexpert.playstore.FakeCatalog
import io.devexpert.playstore.FakeImagePublisher
import io.devexpert.playstore.FakePublisher
import io.devexpert.playstore.ImageCommands
import io.devexpert.playstore.PlayStoreRelease
import io.devexpert.playstore.ReleaseCommands
import io.devexpert.playstore.TestImages
import io.modelcontextprotocol.kotlin.sdk.CallToolResultBase
import io.modelcontextprotocol.kotlin.sdk.Implementation
import io.modelcontextprotocol.kotlin.sdk.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.TextContent
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PlayStoreToolsTest {
    private val tempFiles = mutableListOf<File>()

    @AfterTest
    fun cleanUp() = tempFiles.forEach { it.delete() }

    private fun bundle() = File.createTempFile("app", ".aab").also { tempFiles += it }.absolutePath

    private fun <T> withClient(
        publisher: FakePublisher,
        catalog: FakeCatalog = FakeCatalog(),
        imagePublisher: FakeImagePublisher = FakeImagePublisher(),
        block: suspend (Client) -> T,
    ): T = runBlocking {
        withTimeout(TIMEOUT_MS) {
            val server = Server(
                Implementation("test-server", "0"),
                ServerOptions(ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false))),
            )
            PlayStoreTools(ReleaseCommands(publisher), CatalogQueries(catalog), ImageCommands(imagePublisher)).registerTools(server)
            val client = Client(Implementation("test-client", "0"))
            val (clientSide, serverSide) = InMemoryTransport.linkedPair()
            server.connect(serverSide)
            client.connect(clientSide)
            try {
                block(client)
            } finally {
                client.close()
                server.close()
            }
        }
    }

    private fun CallToolResultBase.text() = content.filterIsInstance<TextContent>().joinToString("\n") { it.text.orEmpty() }

    @Test
    fun `registers the eight tools`() {
        val names = withClient(FakePublisher()) { client -> client.listTools()!!.tools.map { it.name } }

        assertEquals(
            setOf(
                "deploy_app",
                "promote_release",
                "update_release_notes",
                "get_releases",
                "get_app_details",
                "replace_store_images",
                "get_store_listings",
                "list_subscriptions",
            ),
            names.toSet(),
        )
    }

    private fun callDetails(arguments: Map<String, Any?>, catalog: FakeCatalog = FakeCatalog()) =
        withClient(FakePublisher(), catalog) { client -> client.callTool("get_app_details", arguments) as CallToolResultBase }

    @Test
    fun `the listing and subscription tools answer for a package and require it`() {
        listOf("get_store_listings" to "en-US", "list_subscriptions" to "premium").forEach { (tool, expected) ->
            withClient(FakePublisher(), FakeCatalog()) { client ->
                val ok = client.callTool(tool, mapOf("packageName" to "com.example.app")) as CallToolResultBase
                val missing = client.callTool(tool, emptyMap<String, Any?>()) as CallToolResultBase

                assertTrue(ok.text().contains(expected))
                assertEquals(true, missing.isError)
            }
        }
    }

    @Test
    fun `a null packageName is reported as missing`() {
        withClient(FakePublisher(), FakeCatalog()) { client ->
            val result = client.callTool("list_subscriptions", mapOf("packageName" to null)) as CallToolResultBase

            assertTrue(result.text().contains("packageName is required"), result.text())
        }
    }

    @Test
    fun `get_app_details requires packageName and language`() {
        val required = withClient(FakePublisher()) { client ->
            client.listTools()!!.tools.single { it.name == "get_app_details" }.inputSchema.required
        }

        assertEquals(listOf("packageName", "language"), required)
    }

    @Test
    fun `get_app_details returns the listing of the requested language`() {
        val result = callDetails(mapOf("packageName" to "com.example.app", "language" to "en-US"))

        assertNotEquals(true, result.isError)
        assertContains(result.text(), "\"language\": \"en-US\"")
    }

    @Test
    fun `get_app_details rejects a missing or invalid argument without calling Play`() {
        val catalog = FakeCatalog()

        listOf(
            mapOf("packageName" to "com.example.app"),
            mapOf("language" to "en-US"),
            mapOf("packageName" to "bad name", "language" to "en-US"),
            mapOf("packageName" to "com.example.app", "language" to "not a tag"),
            mapOf("packageName" to 123, "language" to "en-US"),
        ).forEach { arguments -> assertEquals(true, callDetails(arguments, catalog).isError, arguments.toString()) }
        assertTrue(catalog.calls.isEmpty())
    }

    @Test
    fun `get_app_details rejects a numeric package name before calling Play`() {
        val catalog = FakeCatalog()
        val result = callDetails(mapOf("packageName" to 123, "language" to "en-US"), catalog)

        assertEquals(true, result.isError)
        assertContains(result.text(), "packageName")
        assertTrue(catalog.calls.isEmpty())
    }

    @Test
    fun `get_app_details reports a Play failure as an error result`() {
        val result = callDetails(
            mapOf("packageName" to "com.example.app", "language" to "en-US"),
            FakeCatalog(IllegalStateException("boom")),
        )

        assertEquals(true, result.isError)
        assertContains(result.text(), "boom")
    }

    @Test
    fun `deploy_app schema documents inAppUpdatePriority as an optional integer`() {
        val schema = withClient(FakePublisher()) { client ->
            client.listTools()!!.tools.single { it.name == "deploy_app" }.inputSchema
        }

        val property = schema.properties["inAppUpdatePriority"]!!.jsonObject
        assertEquals("integer", property["type"]!!.jsonPrimitive.content)
        assertContains(property["description"]!!.jsonPrimitive.content, "urgent")
        assertFalse("inAppUpdatePriority" in schema.required.orEmpty())
    }

    @Test
    fun `deploy_app schema documents sendForReview as an optional boolean`() {
        val schema = withClient(FakePublisher()) { client ->
            client.listTools()!!.tools.single { it.name == "deploy_app" }.inputSchema
        }

        val property = schema.properties["sendForReview"]!!.jsonObject
        assertEquals("boolean", property["type"]!!.jsonPrimitive.content)
        assertContains(property["description"]!!.jsonPrimitive.content, "Play Console")
        assertFalse("sendForReview" in schema.required.orEmpty())
    }

    @Test
    fun `promote_release description says the priority is kept`() {
        val description = withClient(FakePublisher()) { client ->
            client.listTools()!!.tools.single { it.name == "promote_release" }.description
        }

        assertContains(description.orEmpty(), "in-app update priority")
    }

    @Test
    fun `deploy_app without confirm is a dry run and does not reach the publisher`() {
        val publisher = FakePublisher()
        val args = mapOf("packageName" to "com.example.app", "track" to "internal", "apkPath" to bundle())

        val result = withClient(publisher) { it.callTool("deploy_app", args)!! }

        assertNotEquals(true, result.isError)
        assertContains(result.text(), "DRY RUN")
        assertTrue(publisher.deployCalls.isEmpty())
    }

    @Test
    fun `deploy_app with confirm calls the publisher`() {
        val publisher = FakePublisher()
        val args = mapOf("packageName" to "com.example.app", "track" to "beta", "apkPath" to bundle(), "confirm" to true)

        val result = withClient(publisher) { it.callTool("deploy_app", args)!! }

        assertContains(result.text(), "SUCCESS")
        assertEquals(1, publisher.deployCalls.size)
        assertEquals("beta", publisher.deployCalls.single().track)
    }

    @Test
    fun `invalid request is an error result and never reaches the publisher`() {
        val publisher = FakePublisher()
        val args = mapOf("packageName" to "not a package", "track" to "internal", "apkPath" to bundle(), "confirm" to true)

        val result = withClient(publisher) { it.callTool("deploy_app", args)!! }

        assertEquals(true, result.isError)
        assertContains(result.text(), "Invalid request")
        assertTrue(publisher.deployCalls.isEmpty())
    }

    @Test
    fun `promotion to production is rejected`() {
        val publisher = FakePublisher()
        val args = mapOf(
            "packageName" to "com.example.app",
            "fromTrack" to "beta",
            "toTrack" to "production",
            "versionCode" to 141,
            "confirm" to true,
        )

        val result = withClient(publisher) { it.callTool("promote_release", args)!! }

        assertEquals(true, result.isError)
        assertTrue(publisher.promoteCalls.isEmpty())
    }

    @Test
    fun `promote_release with confirm calls the publisher`() {
        val publisher = FakePublisher()
        val args = mapOf(
            "packageName" to "com.example.app",
            "fromTrack" to "internal",
            "toTrack" to "alpha",
            "versionCode" to 141,
            "confirm" to true,
        )

        val result = withClient(publisher) { it.callTool("promote_release", args)!! }

        assertNotEquals(true, result.isError)
        assertEquals(141L, publisher.promoteCalls.single().versionCode)
    }

    @Test
    fun `update_release_notes with empty notes is rejected`() {
        val publisher = FakePublisher()
        val args = mapOf(
            "packageName" to "com.example.app",
            "track" to "beta",
            "versionCode" to 141,
            "releaseNotes" to buildJsonObject { },
            "confirm" to true,
        )

        val result = withClient(publisher) { it.callTool("update_release_notes", args)!! }

        assertEquals(true, result.isError)
        assertTrue(publisher.notesCalls.isEmpty())
    }

    @Test
    fun `update_release_notes with confirm calls the publisher`() {
        val publisher = FakePublisher()
        val args = mapOf(
            "packageName" to "com.example.app",
            "track" to "beta",
            "versionCode" to 141,
            "releaseNotes" to buildJsonObject { put("en-US", "Fixes") },
            "confirm" to true,
        )

        val result = withClient(publisher) { it.callTool("update_release_notes", args)!! }

        assertNotEquals(true, result.isError)
        assertEquals(mapOf("en-US" to "Fixes"), publisher.notesCalls.single().releaseNotes)
    }

    @Test
    fun `get_releases returns the releases as JSON`() {
        val release = PlayStoreRelease("internal", "completed", listOf(141L), null, "1.0")
        val publisher = FakePublisher(releases = listOf(release))

        val result = withClient(publisher) { it.callTool("get_releases", mapOf("packageName" to "com.example.app"))!! }

        assertFalse(result.isError == true)
        assertContains(result.text(), "\"track\": \"internal\"")
        assertEquals(listOf("com.example.app"), publisher.listCalls)
    }

    @Test
    fun `get_releases without packageName is an error result`() {
        val publisher = FakePublisher()

        val result = withClient(publisher) { it.callTool("get_releases", emptyMap())!! }

        assertEquals(true, result.isError)
        assertContains(result.text(), "packageName is required")
        assertTrue(publisher.listCalls.isEmpty())
    }

    @Test
    fun `publisher failure becomes an error result instead of crashing the server`() {
        val publisher = FakePublisher(failure = IllegalStateException("quota exceeded"))

        val result = withClient(publisher) { it.callTool("get_releases", mapOf("packageName" to "com.example.app"))!! }

        assertEquals(true, result.isError)
        assertContains(result.text(), "quota exceeded")
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }

    private fun <T> withImages(imagePublisher: FakeImagePublisher, block: suspend (Client, TestImages) -> T): T {
        val images = TestImages()
        try {
            return withClient(FakePublisher(), FakeCatalog(), imagePublisher) { client -> block(client, images) }
        } finally {
            images.close()
        }
    }

    private fun replacementArgs(path: String, confirm: Any? = null, sendForReview: Any? = null): Map<String, Any?> = buildMap {
        put("packageName", "com.example.app")
        put(
            "replacements",
            JsonArray(
                listOf(
                    buildJsonObject {
                        put("language", JsonPrimitive("en-US"))
                        put("imageType", JsonPrimitive("phoneScreenshots"))
                        put("imagePaths", JsonArray(listOf(JsonPrimitive(path))))
                    },
                ),
            ),
        )
        confirm?.let { put("confirm", it) }
        sendForReview?.let { put("sendForReview", it) }
    }

    @Test
    fun `replace_store_images schema requires replacements and offers only supported types`() {
        val schema = withClient(FakePublisher()) { client ->
            client.listTools()!!.tools.single { it.name == "replace_store_images" }.inputSchema
        }

        assertEquals(listOf("packageName", "replacements"), schema.required)
        assertContains(schema.properties.toString(), "phoneScreenshots")
        assertContains(schema.properties.toString(), "sendForReview")
    }

    @Test
    fun `replace_store_images is a dry run unless confirm is true`() {
        val publisher = FakeImagePublisher()

        val result = withImages(publisher) { client, images ->
            client.callTool("replace_store_images", replacementArgs(images.png("a.png", 1080, 1920).path))!!
        }

        assertContains(result.text(), "DRY RUN")
        assertTrue(publisher.calls.isEmpty())
    }

    @Test
    fun `replace_store_images writes only with confirm true and holds back unless sendForReview`() {
        val publisher = FakeImagePublisher()

        val result = withImages(publisher) { client, images ->
            client.callTool("replace_store_images", replacementArgs(images.png("a.png", 1080, 1920).path, confirm = true))!!
        }

        assertNotEquals(true, result.isError)
        assertContains(result.text(), "SUCCESS")
        assertEquals(listOf(false), publisher.calls.map { it.sendForReview })
    }

    @Test
    fun `replace_store_images passes sendForReview through only when true`() {
        val publisher = FakeImagePublisher()

        withImages(publisher) { client, images ->
            client.callTool(
                "replace_store_images",
                replacementArgs(images.png("a.png", 1080, 1920).path, confirm = true, sendForReview = true),
            )
        }

        assertEquals(listOf(true), publisher.calls.map { it.sendForReview })
    }

    @Test
    fun `replace_store_images rejects a bad image without calling Play`() {
        val publisher = FakeImagePublisher()

        val result = withImages(publisher) { client, images ->
            client.callTool("replace_store_images", replacementArgs(images.png("tiny.png", 10, 10).path, confirm = true))!!
        }

        assertEquals(true, result.isError)
        assertContains(result.text(), "320-3840")
        assertTrue(publisher.calls.isEmpty())
    }

    @Test
    fun `replace_store_images rejects non-boolean flags and a non-array replacements`() {
        val publisher = FakeImagePublisher()

        val results = withImages(publisher) { client, images ->
            val path = images.png("a.png", 1080, 1920).path
            listOf(
                client.callTool("replace_store_images", replacementArgs(path, confirm = "true"))!!,
                client.callTool("replace_store_images", replacementArgs(path, sendForReview = "true"))!!,
                client.callTool("replace_store_images", mapOf("packageName" to "com.example.app", "replacements" to path))!!,
            )
        }

        assertTrue(results.all { it.isError == true })
        assertTrue(publisher.calls.isEmpty())
    }
}
