package io.github.benidrissa.lectio.ai

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class DeviceAndCatalogTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val texts = AiTexts(context)

    // ---- local support ------------------------------------------------------------------------------------------------

    @Test
    fun `a 64-bit phone with enough memory supports the model on the phone`() {
        assertTrue(DeviceProfile(is64Bit = true, totalMemoryBytes = 8_000_000_000L).localSupported)
        assertTrue(DeviceProfile(is64Bit = true, totalMemoryBytes = 11_500_000_000L).localSupported)
        // A "6 GB" phone reports a little less than 6.
        assertTrue(DeviceProfile(is64Bit = true, totalMemoryBytes = 5_800_000_000L).localSupported)
    }

    @Test
    fun `too little memory does not support it`() {
        assertFalse(DeviceProfile(is64Bit = true, totalMemoryBytes = 3_800_000_000L).localSupported)
        assertFalse(DeviceProfile(is64Bit = true, totalMemoryBytes = 5_499_999_999L).localSupported)
        assertTrue(DeviceProfile(is64Bit = true, totalMemoryBytes = DeviceProfile.MIN_TOTAL_MEMORY_BYTES).localSupported)
        assertFalse(DeviceProfile(is64Bit = true, totalMemoryBytes = 0L).localSupported)
    }

    @Test
    fun `a 32-bit phone never supports it, whatever its memory`() {
        assertFalse(DeviceProfile(is64Bit = false, totalMemoryBytes = 16_000_000_000L).localSupported)
    }

    @Test
    fun `the profile is read from the phone's abis, process and memory`() {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo().apply { totalMem = 7_600_000_000L }
        shadowOf(manager).setMemoryInfo(memory)
        ReflectionHelpers.setStaticField(Build::class.java, "SUPPORTED_64_BIT_ABIS", arrayOf("arm64-v8a"))
        assertEquals(DeviceProfile(true, 7_600_000_000L), DeviceProfile.read(context) { true })

        ReflectionHelpers.setStaticField(Build::class.java, "SUPPORTED_64_BIT_ABIS", emptyArray<String>())
        assertFalse(DeviceProfile.read(context) { true }.is64Bit)

        ReflectionHelpers.setStaticField(Build::class.java, "SUPPORTED_64_BIT_ABIS", arrayOf("arm64-v8a"))
        assertFalse("a 32-bit process cannot load the 64-bit library", DeviceProfile.read(context) { false }.is64Bit)
    }

    // ---- catalogue ----------------------------------------------------------------------------------------------------

    @Test
    fun `the catalogue holds the verified models`() {
        val entries = ModelCatalog.build(texts)
        assertEquals(listOf("gemma-4-e4b", "gemma-4-e2b", "qwen2.5-1.5b"), entries.map { it.info.id })

        val large = entries.first { it.info.id == ModelCatalog.GEMMA_E4B_ID }
        assertEquals(
            "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm",
            large.url,
        )
        assertEquals(3_659_530_240L, large.info.sizeBytes)
        assertEquals(12, large.info.minRamGb)
        assertEquals(8192, large.contextTokens)

        val gemma = entries.first { it.info.id == ModelCatalog.GEMMA_ID }
        assertEquals(
            "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
            gemma.url,
        )
        assertEquals(2_588_147_712L, gemma.info.sizeBytes)
        assertEquals(8, gemma.info.minRamGb)

        val qwen = entries.first { it.info.id == ModelCatalog.QWEN_ID }
        assertTrue(qwen.url.startsWith("https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/"))
        assertTrue(qwen.url.endsWith(".litertlm"))
        assertEquals(1_597_922_856L, qwen.info.sizeBytes)
        assertEquals(4096, qwen.contextTokens)
        assertTrue(qwen.info.minRamGb < gemma.info.minRamGb)
        assertTrue(qwen.info.sizeBytes < gemma.info.sizeBytes)
        assertTrue(gemma.info.minRamGb < large.info.minRamGb)
        assertTrue(gemma.info.sizeBytes < large.info.sizeBytes)

        for (entry in entries) {
            assertEquals("Apache 2.0", entry.info.license)
            assertTrue(entry.url.startsWith("https://"))
            assertTrue(entry.info.note.isNotBlank())
        }
    }

    @Test
    fun `the list goes from the model that asks the most of the phone to the one that asks the least`() {
        val entries = ModelCatalog.build(texts)
        assertEquals(entries.map { it.info.minRamGb }.sortedDescending(), entries.map { it.info.minRamGb })
        assertEquals(entries.map { it.info.sizeBytes }.sortedDescending(), entries.map { it.info.sizeBytes })
        assertEquals(entries.size, entries.map { it.info.id }.toSet().size)
        assertEquals(entries.size, entries.map { it.url }.toSet().size)
        assertEquals(entries.size, entries.map { it.info.name }.toSet().size)
    }

    @Test
    fun `the notes say honestly what each model needs, in French`() {
        val notes = ModelCatalog.build(texts).associate { it.info.id to it.info.note }
        assertEquals(
            "Pour les téléphones récents avec 8 Go de mémoire ou plus. Téléchargement de 2,6 Go. Modèle ouvert de Google, qui comprend bien le français.",
            notes.getValue(ModelCatalog.GEMMA_ID),
        )
        assertEquals(
            "Pour les téléphones haut de gamme avec 12 Go de mémoire ou plus. Téléchargement de 3,7 Go. Version plus grande de Gemma 4 E2B : plus capable d'après Google, mais plus lente.",
            notes.getValue(ModelCatalog.GEMMA_E4B_ID),
        )
        assertTrue(notes.getValue(ModelCatalog.QWEN_ID).contains("6 Go"))
        assertTrue(notes.getValue(ModelCatalog.QWEN_ID).contains("1,6 Go"))
    }

    @Test
    fun `sizes are written the French way`() {
        assertEquals("3,7 Go", texts.size(3_659_530_240L))
        assertEquals("2,6 Go", texts.size(2_588_147_712L))
        assertEquals("1,6 Go", texts.size(1_597_922_856L))
        assertEquals("480 Mo", texts.size(480_000_000L))
        assertEquals("1 Mo", texts.size(10L))
    }

    @Test
    fun `every sentence keeps a no-break space before double punctuation and spells quotes the French way`() {
        val fields = R.string::class.java.fields.filter { it.name.startsWith("ai_") }
        assertTrue(fields.size > 30)
        for (field in fields) {
            val value = context.getString(field.getInt(null), 1, 1)
            assertTrue("${field.name} is empty", value.isNotBlank())
            assertFalse("${field.name}: ordinary space before double punctuation: $value", Regex("[^\\u00a0\\s][ ][:;?!]").containsMatchIn(value))
            assertFalse("${field.name}: straight double quotes: $value", value.contains('"'))
            assertFalse("${field.name} ends with an exclamation mark: $value", value.trimEnd().endsWith("!"))
            assertNotEquals("${field.name} is a placeholder", "TODO", value.trim())
        }
    }
}
