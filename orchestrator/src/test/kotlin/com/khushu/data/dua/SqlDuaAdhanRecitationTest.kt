package com.khushu.data.dua

import com.khushu.data.adhan.SqlAdhanSource
import com.khushu.data.quran.SqlRecitationSource
import com.khushu.data.store.AssetResolver
import com.khushu.data.store.JdbcSqlStore
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assumptions.assumeTrue

/** SQL-backed Dua / Adhan / Recitation against the real packs (device parity via Jdbc). */
class SqlDuaAdhanRecitationTest {

    private val packsRoot: File =
        generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "data/packs/content.db").exists() }
            ?: generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
                .firstOrNull { File(it, "khushu-data-api/data/packs/content.db").exists() }
                ?.let { File(it, "khushu-data-api/data/packs") }
            ?: File("missing")

    private val have get() = File(packsRoot, "content.db").isFile && File(packsRoot, "audio.db").isFile
    private val haveDua get() = File(packsRoot, "content.db").isFile

    @Test fun duasLoad() = runTest {
        assumeTrue(haveDua)
        JdbcSqlStore(File(packsRoot, "content.db")).use { s ->
            val src = SqlDuaSource(s, AssetResolver())
            val duas = src.duas()
            assertEquals(491, duas.size)
            assertTrue(duas.first().arabic.isNotBlank())
            // audioUrl resolved to a GH mirror URL (not a bare relative path)
            val withAudio = duas.first { it.audioUrl != null }
            assertTrue(withAudio.audioUrl!!.startsWith("https://"), withAudio.audioUrl ?: "")
            assertEquals(1, src.dua(1)?.id)
            assertTrue(src.categories().isNotEmpty())
            assertTrue(src.bySubcategory(duas.first().subcategory).isNotEmpty())
            // v2026.11 canonical blocks are read from the pack, not parsed in the host.
            assertTrue(src.dua(1)?.blocks?.virtue?.isNotEmpty() == true, "id 1 virtue blocks missing")
            val names = src.dua(80)?.blocks?.explanation.orEmpty()
            assertTrue(names.any { it.type.name == "HEADING" && it.level == 1 }, "id 80 heading missing")
            assertTrue(names.any { it.type.name == "HEADING" && it.level == 2 }, "id 80 subheading missing")
        }
    }

    @Test fun taxonomyAndMpreaExtensionsWorkCleanly() = runTest {
        assumeTrue(haveDua)
        JdbcSqlStore(File(packsRoot, "content.db")).use { s ->
            val src = SqlDuaSource(s, AssetResolver())
            val allCats = src.allCategories()
            assertTrue(allCats.size > 30, "expected canonical + extra collections, got ${allCats.size}")
            val alMathurat = src.bySubcategory("al-mathurat")
            assertEquals(26, alMathurat.size)
            assertNotNull(src.dua(alMathurat.first().id))

            val domains = src.categoryDomains()
            assertTrue(domains.any { it.categorySlug == "hajj-and-umrah" })
            assertTrue(domains.any { it.categorySlug == "tafsir-tadabbur" && it.primaryDomain == "quran" })

            val hajjHits = src.searchReadings("meeqat")
            assertTrue(hajjHits.any { it.categorySlug == "hajj-and-umrah" }, "FTS should match ingested Hajj guides")

            val quranFiltered = src.searchReadings("creation", domainFilter = "quran")
            assertTrue(quranFiltered.all { it.domain == "quran" })
        }
    }

    @Test fun adhanCatalog() = runTest {
        assumeTrue(have)
        JdbcSqlStore(File(packsRoot, "audio.db")).use { s ->
            val src = SqlAdhanSource(s)
            assertEquals(178, src.entries().size)
            assertEquals(166, src.standard().size)
            assertTrue(src.reciters().isNotEmpty())
            val e = src.entries().first()
            assertTrue(e.file.startsWith("assets/"), e.file)
            assertTrue(e.sha256.length == 64, e.sha256)
            assertNotNull(src.entry(e.id))
        }
    }

    @Test fun recitationIndexAndTimings() = runTest {
        assumeTrue(have)
        JdbcSqlStore(File(packsRoot, "audio.db")).use { s ->
            val src = SqlRecitationSource(s)
            val reciters = src.reciters()
            assertEquals(18, reciters.size)
            val r = reciters.first()
            assertTrue(r.urlTemplate!!.contains("quranicaudio"), r.urlTemplate ?: "")
            val timings = src.timings(r.id)
            assertEquals(114, timings.size)
            val alFatihah = src.chapterTimings(r.id, 1)!!
            assertEquals(1, alFatihah.chapter)
            assertTrue(alFatihah.verses.isNotEmpty())
            assertEquals(1, alFatihah.verses.first().verse)
            assertTrue(alFatihah.verses.first().segments.isNotEmpty())
        }
    }
}
