package dev.pockettts.android.data

import android.content.ContextWrapper
import dev.pockettts.core.Audio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VoiceListTest {
    @get:Rule val tmp = TemporaryFolder()
    private val english = Catalog.bundle("english_2026-04")!!
    private val german = Catalog.bundle("german")!!
    private val dutch = Catalog.bundle("dutch")!!

    private fun mine(name: String, at: Long, defaultFor: List<BundleSpec> = emptyList()) = VoiceRow(
        "c:$name", "c:$name", name, listOf(english, german), mine = true, onPhone = true, recommended = false,
        about = "Cloned from a recording", defaultFor = defaultFor, createdAt = at,
    )

    private fun builtin(spec: BundleSpec, onPhone: Set<String>, default: String? = null) = spec.voices.map { v ->
        VoiceRow(
            "${spec.id}/b:${v.key}", "b:${v.key}", v.label, listOf(spec), mine = false, onPhone = v.key in onPhone,
            recommended = Catalog.isRecommended(spec, v), about = v.gender.replaceFirstChar { it.uppercase() },
            defaultFor = if (v.key == default) listOf(spec) else emptyList(),
        )
    }

    private val rows = listOf(mine("Zoe", 1), mine("adam", 2, listOf(english)), mine("Mum", 3)) +
        builtin(english, setOf("alba", "vera")) + builtin(german, setOf("juergen"), "juergen")

    private fun arrange(filter: VoiceFilter = VoiceFilter.ALL, model: String? = null, sort: VoiceSort = VoiceSort.RECOMMENDED, query: String = "") =
        VoiceList.arrange(rows, filter, model, sort, query)
    private fun List<VoiceSection>.outline() = map { s -> s.title to s.rows.map { it.name } }

    @Test fun recommendedOrderShowsEveryVoiceOnce() {
        val s = arrange()
        assertEquals(listOf("In use", "My voices", "Recommended", "Downloaded", "More voices"), s.map { it.title })
        assertEquals(listOf("adam", "Jürgen"), s[0].rows.map { it.name })
        assertEquals("newest first", listOf("Mum", "Zoe"), s[1].rows.map { it.name })
        assertEquals(listOf("Vera"), s[3].rows.map { it.name })
        val keys = s.flatMap { it.rows }.map { it.key }
        assertEquals(rows.size, keys.size)
        assertEquals(rows.size, keys.toSet().size)
    }

    @Test fun oneLanguageOnlyCountsItsOwnDefault() {
        val s = arrange(model = "german").outline().toMap()
        assertEquals(listOf("Jürgen"), s["In use"])
        assertEquals(listOf("Mum", "adam", "Zoe"), s["My voices"])
    }

    @Test fun filters() {
        assertEquals(setOf("Alba", "Vera", "Jürgen"), arrange(VoiceFilter.DOWNLOADED).flatMap { it.rows }.map { it.name }.toSet())
        assertEquals(setOf("Zoe", "adam", "Mum"), arrange(VoiceFilter.MINE).flatMap { it.rows }.map { it.name }.toSet())
        assertTrue(arrange(VoiceFilter.RECOMMENDED).flatMap { it.rows }.all { it.recommended })
    }

    @Test fun sorts() {
        assertEquals(listOf("adam", "Alba", "Alba", "Anna", "Anna", "Azelma"), arrange(sort = VoiceSort.NAME).single().rows.take(6).map { it.name })
        assertEquals(listOf("My voices", "English", "German"), arrange(sort = VoiceSort.LANGUAGE).map { it.title })
        assertEquals("downloaded first", "Jürgen", arrange(sort = VoiceSort.LANGUAGE).last().rows.first().name)
        assertEquals(listOf("Mum", "adam", "Zoe"), arrange(sort = VoiceSort.NEWEST).first().rows.map { it.name })
    }

    @Test fun search() {
        assertEquals(setOf("Alba"), arrange(query = "ALB").flatMap { it.rows }.map { it.name }.toSet())
        val men = arrange(query = "male german", sort = VoiceSort.NAME).single().rows
        assertTrue(men.isNotEmpty() && men.all { it.about == "Male" && it.models == listOf(german) })
        assertTrue(arrange(query = "nobody").isEmpty())
    }

    @Test fun recommendationsAreFewAndIncludeTheDefault() {
        for (b in Catalog.bundles) {
            val r = b.voices.filter { Catalog.isRecommended(b, it) }
            assertTrue(b.id, r.any { it.key == b.defaultVoice })
            assertTrue("${b.id}: ${r.size}", r.size in 1..5)
        }
        assertEquals(listOf("alba", "juergen"), listOf(english, german).map { b -> b.voices.first { Catalog.isRecommended(b, it) }.key })
    }

    @Test fun myVoicesAreListedEvenIfNoModelCanCloneThem() {
        val storage = AppStorage(tmp.newFolder("boot"), { File(tmp.root, "private") }, { true })
        val voices = VoiceStore(ContextWrapper(null), storage)
        voices.createCustom("Dad", VoiceOrigin.RECORDED, "", Audio(FloatArray(24_000) { 0.1f }, 24_000), true)
        val loaded = VoiceList.load(listOf(dutch), voices) { "b:daan" }
        val dad = loaded.single { it.mine }
        assertTrue(dad.models.isEmpty())
        assertEquals(listOf(dutch), loaded.single { it.voiceId == "b:daan" }.defaultFor)
        val shown = VoiceList.arrange(loaded, VoiceFilter.ALL, "dutch", VoiceSort.RECOMMENDED)
        assertTrue(shown.flatMap { it.rows }.any { it.mine })
        assertEquals(listOf(english), VoiceList.load(listOf(english, dutch), voices) { null }.single { it.mine }.models)
    }
}
