package eu.kanade.tachiyomi.animeextension.it.hentaisaturn

import android.app.Application
import android.content.SharedPreferences
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.ParsedAnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.util.asJsoup
import okhttp3.Headers
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class HentaiSaturn : ConfigurableAnimeSource, ParsedAnimeHttpSource() {

    override val name = "HentaiSaturn"
    override val baseUrl = "https://www.hentaisaturn.tv"
    override val lang = "it"
    override val supportsLatest = true

    private val preferences: SharedPreferences by lazy {
        Injekt.get<Application>().getSharedPreferences("source_$id", 0x0000)
    }

    private fun formatTitle(titlestring: String): String =
        titlestring
            .replace("(ITA) ITA", "Dub ITA")
            .replace("(ITA)", "Dub ITA")
            .replace("Sub ITA", "")
            .trim()

    // ── Popular (/toplist usa a.hs-rankrow) ──────────────────────────────────

    override fun popularAnimeSelector(): String = "a.hs-rankrow"

    override fun popularAnimeRequest(page: Int): Request =
        GET(if (page == 1) "$baseUrl/toplist" else "$baseUrl/toplist?page=$page")

    override fun popularAnimeFromElement(element: Element): SAnime {
        val anime = SAnime.create()
        val img = element.selectFirst("img")
        anime.setUrlWithoutDomain(element.attr("href"))
        anime.title = formatTitle(
            element.selectFirst("h3.hs-rankrow__title")?.text()
                ?: img?.attr("alt").orEmpty(),
        )
        anime.thumbnail_url = img?.attr("abs:src")
        return anime
    }

    override fun popularAnimeNextPageSelector(): String = "a[rel=next], li.page-item.active:not(li:last-child)"

    // ── Latest (/newest usa a.hs-card) ───────────────────────────────────────

    override fun latestUpdatesSelector(): String = "a.hs-card"

    override fun latestUpdatesRequest(page: Int): Request = GET("$baseUrl/newest?page=$page")

    override fun latestUpdatesFromElement(element: Element): SAnime {
        val anime = SAnime.create()
        val img = element.selectFirst("img")
        anime.setUrlWithoutDomain(element.attr("href"))
        anime.title = formatTitle(img?.attr("alt")?.ifBlank { element.attr("title") }.orEmpty())
        anime.thumbnail_url = img?.attr("abs:src")
        return anime
    }

    override fun latestUpdatesNextPageSelector(): String = "a[rel=next], li.page-item.active:not(li:last-child)"

    // ── Search (/filter usa a.hs-card) ───────────────────────────────────────

    override fun searchAnimeSelector(): String = "a.hs-card"

    override fun searchAnimeFromElement(element: Element): SAnime = latestUpdatesFromElement(element)

    override fun searchAnimeNextPageSelector(): String = "a[rel=next], li.page-item.active:not(li:last-child)"

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val parameters = getSearchParameters(filters)
        val searchPart = if (query.isNotBlank()) "search=$query" else ""
        val combined = listOf(searchPart, parameters.trimStart('&'))
            .filter { it.isNotBlank() }
            .joinToString("&")
        return if (combined.isEmpty()) {
            GET("$baseUrl/filter?page=$page")
        } else {
            GET("$baseUrl/filter?$combined&page=$page")
        }
    }

    // ── Details ──────────────────────────────────────────────────────────────

    override fun animeDetailsParse(document: Document): SAnime {
        val anime = SAnime.create()
        anime.title = formatTitle(
            document.selectFirst("h1, div.container.hentai-title-as b")?.text().orEmpty(),
        )
        anime.thumbnail_url = document.selectFirst("meta[property='og:image']")?.attr("content")
            ?: document.selectFirst("img.img-fluid.cover-anime, img[src*='/locandine/']")?.attr("abs:src")
        anime.genre = document.select("a.badge.generi-as, a[href*='categories']").joinToString { it.text() }
        val desc = document.selectFirst("div#full-trama, div#shown-trama, div#trama, meta[name='description']")
            ?.let { if (it.tagName() == "meta") it.attr("content") else it.ownText().ifBlank { it.text() } }
        anime.description = desc
        val txt = document.text()
        anime.status = when {
            txt.contains("In corso", true) -> SAnime.ONGOING
            txt.contains("Finito", true) -> SAnime.COMPLETED
            else -> SAnime.UNKNOWN
        }
        return anime
    }

    // ── Episodes ─────────────────────────────────────────────────────────────

    override fun episodeListParse(response: Response): List<SEpisode> {
        val document = response.asJsoup()
        return document.select(episodeListSelector())
            .distinctBy { it.attr("href") }
            .mapIndexed { i, el ->
                val episode = SEpisode.create()
                episode.setUrlWithoutDomain(el.attr("href"))
                val epText = el.text().trim()
                val num = Regex("""(\d+(?:\.\d+)?)""").find(epText)?.groupValues?.get(1)?.toFloatOrNull()
                    ?: (i + 1).toFloat()
                episode.episode_number = num
                episode.name = epText.ifBlank { "Episodio ${num.toInt()}" }
                episode
            }.reversed()
    }

    override fun episodeListSelector() = "a.bottone-ep, a[href*='/ep/']"

    override fun episodeFromElement(element: Element): SEpisode = throw UnsupportedOperationException()

    // ── Video ─────────────────────────────────────────────────────────────────

    override fun videoListRequest(episode: SEpisode): Request {
        val episodePage = client.newCall(GET(baseUrl + episode.url)).execute().asJsoup()
        val watchUrl = episodePage.selectFirst("a[href*=/watch]")?.attr("abs:href")
            ?: return GET(baseUrl + episode.url)
        return GET(watchUrl)
    }

    override fun videoListParse(response: Response): List<Video> {
        val baseWatchUrl = response.request.url.toString()
        val doc = response.asJsoup()

        val primary = parseVideoFromDoc(doc)
        if (primary.isNotEmpty()) return primary

        // Fallback sul server alternativo (&s=alt) se il principale è vuoto
        val altUrl = if (baseWatchUrl.contains("?")) "$baseWatchUrl&s=alt" else "$baseWatchUrl?s=alt"
        val altDoc = runCatching {
            client.newCall(GET(altUrl, Headers.headersOf("Referer", baseWatchUrl))).execute().asJsoup()
        }.getOrNull() ?: return emptyList()

        return parseVideoFromDoc(altDoc)
    }

    private fun parseVideoFromDoc(document: Document): List<Video> {
        val referer = document.location()
        val html = document.html()

        val url = Regex("""file\s*:\s*["']([^"']+\.(?:m3u8|mp4)[^"']*)["']""")
            .find(html)?.groupValues?.get(1)
            ?: document.selectFirst("source[src], video[src]")?.attr("abs:src").orEmpty()

        if (url.isBlank() || url.contains("a-ads.com", true)) return emptyList()

        return if (url.contains(".m3u8")) {
            runCatching {
                val playlist = client.newCall(GET(url, Headers.headersOf("Referer", referer))).execute().body.string()
                val qualities = Regex("""RESOLUTION=\d+x(\d+)""").findAll(playlist).map { "${it.groupValues[1]}p" }.toList()
                val links = Regex("""(?m)^(?!#)[^\s]+""").findAll(playlist).map { it.value }.toList()
                if (links.isEmpty()) return listOf(Video(url, "HLS", url, headers = Headers.headersOf("Referer", referer)))
                links.mapIndexed { i, link ->
                    val full = if (link.startsWith("http")) link else url.substringBeforeLast("/") + "/" + link.removePrefix("./")
                    Video(full, qualities.getOrElse(i) { "Q${i + 1}" }, full, headers = Headers.headersOf("Referer", referer))
                }
            }.getOrElse { listOf(Video(url, "HLS", url, headers = Headers.headersOf("Referer", referer))) }
        } else {
            listOf(Video(url, "Qualità predefinita", url, headers = Headers.headersOf("Referer", referer)))
        }
    }

    override fun videoListSelector() = throw UnsupportedOperationException()
    override fun videoFromElement(element: Element) = throw UnsupportedOperationException()
    override fun videoUrlParse(document: Document) = throw UnsupportedOperationException()

    override fun List<Video>.sort(): List<Video> {
        val quality = preferences.getString("preferred_quality", "1080")!!
        return sortedByDescending { it.quality.contains(quality) }
    }

    // ── Filters ───────────────────────────────────────────────────────────────

    internal class Genre(val id: String) : AnimeFilter.CheckBox(id)
    private class GenreList(genres: List<Genre>) : AnimeFilter.Group<Genre>("Generi", genres)
    private fun getGenres() = listOf(
        Genre("3D"),
        Genre("Ahegao"),
        Genre("Anal"),
        Genre("BDSM"),
        Genre("Big Boobs"),
        Genre("Blow Job"),
        Genre("Bondage"),
        Genre("Boob Job"),
        Genre("Censored"),
        Genre("Comedy"),
        Genre("Cosplay"),
        Genre("Creampie"),
        Genre("Dark Skin"),
        Genre("Erotic Game"),
        Genre("Facial"),
        Genre("Fantasy"),
        Genre("Filmed"),
        Genre("Foot Job"),
        Genre("Futanari"),
        Genre("Gangbang"),
        Genre("Glasses"),
        Genre("Hand Job"),
        Genre("Harem"),
        Genre("HD"),
        Genre("Horror"),
        Genre("Incest"),
        Genre("Inflation"),
        Genre("Lactation"),
        Genre("Loli"),
        Genre("Maid"),
        Genre("Masturbation"),
        Genre("Milf"),
        Genre("Mind Break"),
        Genre("Mind Control"),
        Genre("Monster"),
        Genre("NTR"),
        Genre("Nurse"),
        Genre("Orgy"),
        Genre("Plot"),
        Genre("POV"),
        Genre("Pregnant"),
        Genre("Public Sex"),
        Genre("Rape"),
        Genre("Reverse Rape"),
        Genre("Rimjob"),
        Genre("Scat"),
        Genre("School Girl"),
        Genre("Shota"),
        Genre("Softcore"),
        Genre("Swimsuit"),
        Genre("Teacher"),
        Genre("Tentacle"),
        Genre("Threesome"),
        Genre("Toys"),
        Genre("Trap"),
        Genre("Tsundere"),
        Genre("Ugly Bastard"),
        Genre("Uncensored"),
        Genre("Vanilla"),
        Genre("Virgin"),
        Genre("Watersports"),
        Genre("X-Ray"),
        Genre("Yaoi"),
        Genre("Yuri"),
    )

    internal class Year(val id: String) : AnimeFilter.CheckBox(id)
    private class YearList(years: List<Year>) : AnimeFilter.Group<Year>("Anno di Uscita", years)
    private fun getYears() = (1996..2026).map { Year(it.toString()) }

    internal class State(val id: String, name: String) : AnimeFilter.CheckBox(name)
    private class StateList(states: List<State>) : AnimeFilter.Group<State>("Stato", states)
    private fun getStates() = listOf(
        State("0", "In corso"),
        State("1", "Finito"),
        State("2", "Non rilasciato"),
        State("3", "Droppato"),
    )

    internal class Lang(val id: String, name: String) : AnimeFilter.CheckBox(name)
    private class LangList(langs: List<Lang>) : AnimeFilter.Group<Lang>("Lingua", langs)
    private fun getLangs() = listOf(
        Lang("0", "Subbato"),
        Lang("1", "Doppiato"),
    )

    override fun getFilterList(): AnimeFilterList = AnimeFilterList(
        AnimeFilter.Header("Ricerca per titolo ignora i filtri e viceversa"),
        GenreList(getGenres()),
        YearList(getYears()),
        StateList(getStates()),
        LangList(getLangs()),
    )

    private fun getSearchParameters(filters: AnimeFilterList): String {
        var totalstring = ""
        var variantgenre = 0
        var variantstate = 0
        var variantyear = 0
        filters.forEach { filter ->
            when (filter) {
                is GenreList -> filter.state.forEach {
                    if (it.state) {
                        totalstring += "&categories%5B${variantgenre++}%5D=${it.id}"
                    }
                }
                is YearList -> filter.state.forEach {
                    if (it.state) {
                        totalstring += "&years%5B${variantyear++}%5D=${it.id}"
                    }
                }
                is StateList -> filter.state.forEach {
                    if (it.state) {
                        totalstring += "&states%5B${variantstate++}%5D=${it.id}"
                    }
                }
                is LangList -> filter.state.forEach {
                    if (it.state) {
                        totalstring += "&language%5B0%5D=${it.id}"
                    }
                }
                else -> {}
            }
        }
        return totalstring
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        ListPreference(screen.context).apply {
            key = "preferred_quality"
            title = "Qualità preferita"
            entries = arrayOf("1080p", "720p", "480p", "360p", "240p", "144p")
            entryValues = arrayOf("1080", "720", "480", "360", "240", "144")
            setDefaultValue("1080")
            summary = "%s"
            setOnPreferenceChangeListener { _, newValue ->
                val index = findIndexOfValue(newValue as String)
                preferences.edit().putString(key, entryValues[index] as String).commit()
            }
        }.also(screen::addPreference)
    }
}
