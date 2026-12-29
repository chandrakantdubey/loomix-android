package app.loomix

import java.net.URLEncoder
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

data class Link(val title: String, val url: String)

/** What an information tool returns: a card for the screen and a compact payload for the model. */
internal data class Info(val card: WorkspaceCard.Info, val payload: JSONObject)

internal val INFO_TOOLS = setOf("web_search", "read_page", "get_news", "get_weather", "lookup", "exchange_rate", "get_time")

internal val wikiLanguages = listOf("en", "hi", "mr", "bn", "ta", "te", "gu", "kn", "ml", "pa", "or")

private fun enc(text: String) = URLEncoder.encode(text, "UTF-8")

internal fun clip(text: String, max: Int) = if (text.length <= max) text else text.take(max - 1).trimEnd() + "…"

internal fun unescapeXml(text: String) = text
    .replace("<![CDATA[", "").replace("]]>", "")
    .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
    .replace("&#39;", "'").replace("&amp;", "&")

internal fun weatherWords(code: Int) = when (code) {
    0 -> "clear sky"; 1 -> "mostly clear"; 2 -> "partly cloudy"; 3 -> "overcast"
    45, 48 -> "fog"; 51, 53, 55 -> "drizzle"; 56, 57 -> "freezing drizzle"
    61 -> "light rain"; 63 -> "rain"; 65 -> "heavy rain"; 66, 67 -> "freezing rain"
    71, 73, 75, 77 -> "snow"; 80, 81 -> "rain showers"; 82 -> "violent rain showers"
    85, 86 -> "snow showers"; 95 -> "thunderstorm"; 96, 99 -> "thunderstorm with hail"
    else -> "mixed weather"
}

internal class InfoTools(
    private val web: Fetcher,
    private val searchKey: () -> String?,
    private val homeCity: () -> String,
    private val now: () -> ZonedDateTime = { ZonedDateTime.now() },
) {
    suspend fun run(name: String, args: JSONObject): Info = when (name) {
        "get_weather" -> weather(args.optString("place").ifBlank { homeCity() })
        "get_news" -> news(args.optString("topic"), args.optString("country", "IN"))
        "lookup" -> lookup(args.optString("topic"), args.optString("language", "en"))
        "exchange_rate" -> rate(args.optString("from"), args.optString("to"), args.optString("amount", "1"))
        "web_search" -> search(args.optString("query"))
        "read_page" -> readPage(args.optString("url"))
        "get_time" -> time(args.optString("place").ifBlank { homeCity() })
        else -> throw ReplyFailure("That lookup isn't available.")
    }

    private fun need(text: String, what: String): String =
        text.trim().takeIf { it.isNotEmpty() && it.length <= 300 && it.none { c -> c.isISOControl() } }
            ?: throw ReplyFailure("I need $what for that.")

    private fun info(label: String, title: String, lines: List<String>, links: List<Link>, payload: JSONObject) =
        Info(WorkspaceCard.Info(label, title, lines, links), payload)

    private suspend fun place(name: String): JSONObject {
        val query = need(name, "a place")
        val body = JSONObject(web.get("https://geocoding-api.open-meteo.com/v1/search?name=${enc(query)}&count=1&language=en"))
        return body.optJSONArray("results")?.optJSONObject(0) ?: throw ReplyFailure("I couldn't find a place called $query.")
    }

    suspend fun weather(name: String): Info {
        val spot = place(name)
        val lat = spot.getDouble("latitude"); val lon = spot.getDouble("longitude")
        val label = listOfNotNull(spot.optString("name"), spot.optString("admin1").takeIf { it.isNotBlank() },
            spot.optString("country").takeIf { it.isNotBlank() }).joinToString(", ")
        val data = JSONObject(web.get("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
            "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m" +
            "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max,weather_code&timezone=auto&forecast_days=4"))
        val current = data.getJSONObject("current")
        val daily = data.getJSONObject("daily")
        val lines = mutableListOf("Now: ${current.getDouble("temperature_2m").toInt()}°C, ${weatherWords(current.getInt("weather_code"))}, " +
            "feels like ${current.getDouble("apparent_temperature").toInt()}°C, humidity ${current.getInt("relative_humidity_2m")}%, " +
            "wind ${current.getDouble("wind_speed_10m").toInt()} km/h")
        val days = JSONArray()
        val times = daily.getJSONArray("time")
        for (i in 0 until minOf(times.length(), 4)) {
            val line = "${times.getString(i)}: ${daily.getJSONArray("temperature_2m_min").getDouble(i).toInt()} to " +
                "${daily.getJSONArray("temperature_2m_max").getDouble(i).toInt()}°C, " +
                "${weatherWords(daily.getJSONArray("weather_code").getInt(i))}, rain chance " +
                "${daily.getJSONArray("precipitation_probability_max").optInt(i)}%"
            if (i > 0) lines += line
            days.put(line)
        }
        val payload = JSONObject().put("place", label).put("now", lines.first()).put("forecast", days)
        return info("Weather", label, lines, listOf(Link("Open-Meteo", "https://open-meteo.com/")), payload)
    }

    suspend fun news(topic: String, country: String): Info {
        val region = country.uppercase(Locale.ROOT).takeIf { it.length == 2 && it.all(Char::isLetter) } ?: "IN"
        val q = topic.trim().take(120)
        val url = if (q.isEmpty()) "https://news.google.com/rss?hl=en-$region&gl=$region&ceid=$region:en"
        else "https://news.google.com/rss/search?q=${enc(q)}&hl=en-$region&gl=$region&ceid=$region:en"
        val items = parseNews(web.get(url)).take(6)
        if (items.isEmpty()) throw ReplyFailure("I found no recent headlines${if (q.isEmpty()) "" else " about $q"}.")
        val payload = JSONObject().put("topic", q.ifEmpty { "top stories" }).put("headlines", JSONArray(items.map {
            JSONObject().put("title", it.title).put("source", it.source).put("published", it.published)
        }))
        return info("Latest news", q.ifEmpty { "Top stories" }, items.map { "${it.title}" },
            items.map { Link("${it.source.ifBlank { "Read" }}: ${clip(it.title, 60)}", it.link) }, payload)
    }

    data class Headline(val title: String, val link: String, val source: String, val published: String)

    fun parseNews(xml: String): List<Headline> =
        Regex("<item>(.*?)</item>", RegexOption.DOT_MATCHES_ALL).findAll(xml).mapNotNull { match ->
            val block = match.groupValues[1]
            fun tag(name: String) = Regex("<$name[^>]*>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL)
                .find(block)?.groupValues?.get(1)?.let(::unescapeXml)?.trim().orEmpty()
            val link = tag("link")
            val source = tag("source")
            var title = unescapeXml(tag("title"))
            if (source.isNotEmpty() && title.endsWith(" - $source")) title = title.removeSuffix(" - $source")
            if (title.isEmpty() || !safeUrl(link)) null else Headline(title, link, source, tag("pubDate"))
        }.toList()

    suspend fun lookup(topic: String, language: String): Info {
        val query = need(topic, "a topic")
        val lang = language.takeIf { it in wikiLanguages } ?: "en"
        var usedLang = lang
        var hits = runCatching { wikiSearch(lang, query) }.getOrDefault(emptyList())
        if (hits.isEmpty() && lang != "en") {
            usedLang = "en"
            hits = wikiSearch("en", query)
        }
        val key = hits.firstOrNull() ?: throw ReplyFailure("I couldn't find anything about $query.")
        val summary = JSONObject(web.get("https://$usedLang.wikipedia.org/api/rest_v1/page/summary/${enc(key).replace("+", "%20")}"))
        val extract = summary.optString("extract").ifBlank { throw ReplyFailure("That page has no summary.") }
        val title = summary.optString("title", query)
        val link = summary.optJSONObject("content_urls")?.optJSONObject("desktop")?.optString("page")
            ?.takeIf { safeUrl(it) } ?: "https://$usedLang.wikipedia.org/wiki/${enc(key)}"
        val payload = JSONObject().put("title", title).put("summary", clip(extract, 1800)).put("source", "Wikipedia")
        return info("Wikipedia", title, listOf(clip(extract, 420)), listOf(Link("Wikipedia: $title", link)), payload)
    }

    private suspend fun wikiSearch(lang: String, query: String): List<String> {
        val body = JSONObject(web.get("https://$lang.wikipedia.org/w/rest.php/v1/search/page?q=${enc(query)}&limit=3"))
        val pages = body.optJSONArray("pages") ?: return emptyList()
        return List(pages.length()) { pages.getJSONObject(it).optString("key") }.filter { it.isNotBlank() }
    }

    suspend fun rate(from: String, to: String, amountText: String): Info {
        val a = from.trim().uppercase(Locale.ROOT)
        val b = to.trim().uppercase(Locale.ROOT)
        if (!Regex("[A-Z]{3}").matches(a) || !Regex("[A-Z]{3}").matches(b)) throw ReplyFailure("I need two currency codes, like USD and INR.")
        val amount = amountText.toBigDecimalOrNull()?.takeIf { it.signum() > 0 && it < java.math.BigDecimal("1000000000000") }
            ?: throw ReplyFailure("I need a positive amount.")
        val data = JSONObject(web.get("https://api.frankfurter.dev/v1/latest?base=$a&symbols=$b"))
        val rate = data.optJSONObject("rates")?.optDouble(b)?.takeIf { !it.isNaN() }
            ?: throw ReplyFailure("I don't have a rate for $a to $b.")
        val value = amount.toDouble() * rate
        val result = "%,.2f".format(Locale.US, value)
        val line = "${amount.toPlainString()} $a = $result $b"
        val date = data.optString("date")
        val payload = JSONObject().put("from", a).put("to", b).put("rate", rate).put("amount", amount.toPlainString())
            .put("result", result).put("date", date).put("source", "European Central Bank via Frankfurter")
        return info("Exchange rate", line, listOf("1 $a = ${"%.4f".format(Locale.US, rate)} $b", "Rates dated $date"),
            listOf(Link("Frankfurter", "https://frankfurter.dev/")), payload)
    }

    suspend fun search(query: String): Info {
        val q = need(query, "something to search for")
        val key = searchKey()?.takeIf { it.isNotBlank() }
        if (key != null) {
            val body = JSONObject().put("query", q).put("search_depth", "basic").put("max_results", 5)
                .put("include_answer", true).put("topic", if (isNewsy(q)) "news" else "general")
            val data = JSONObject(web.post("https://api.tavily.com/search", body.toString(), mapOf("Authorization" to "Bearer $key")))
            val results = data.optJSONArray("results") ?: JSONArray()
            val rows = (0 until results.length()).map { results.getJSONObject(it) }
                .filter { safeUrl(it.optString("url")) }
            if (rows.isEmpty() && data.optString("answer").isBlank()) throw ReplyFailure("The web search found nothing for $q.")
            val answer = data.optString("answer")
            val payload = JSONObject().put("query", q).put("answer", clip(answer, 1200)).put("results", JSONArray(rows.map {
                JSONObject().put("title", clip(it.optString("title"), 120)).put("url", it.optString("url"))
                    .put("snippet", clip(it.optString("content"), 600))
            }))
            val lines = (if (answer.isNotBlank()) listOf(clip(answer, 360)) else emptyList()) +
                rows.take(4).map { clip(it.optString("title"), 90) }
            return info("Web search", q, lines, rows.take(5).map { Link(clip(it.optString("title"), 70), it.optString("url")) }, payload)
        }
        return limitedSearch(q)
    }

    private fun isNewsy(q: String) = Regex("\\b(latest|news|today|yesterday|this week|breaking|score|election)\\b", RegexOption.IGNORE_CASE).containsMatchIn(q)

    private suspend fun limitedSearch(q: String): Info {
        val links = mutableListOf<Link>()
        val lines = mutableListOf<String>()
        val facts = JSONArray()
        runCatching {
            val data = JSONObject(web.get("https://api.duckduckgo.com/?q=${enc(q)}&format=json&no_html=1&skip_disambig=1"))
            val abstract = data.optString("AbstractText")
            val source = data.optString("AbstractURL")
            if (abstract.isNotBlank()) {
                lines += clip(abstract, 360)
                facts.put(JSONObject().put("source", data.optString("AbstractSource")).put("text", clip(abstract, 900)))
                if (safeUrl(source)) links += Link(data.optString("AbstractSource").ifBlank { "Source" }, source)
            }
        }
        runCatching {
            wikiSearch("en", q).take(2).forEach { key ->
                val summary = JSONObject(web.get("https://en.wikipedia.org/api/rest_v1/page/summary/${enc(key).replace("+", "%20")}"))
                val extract = summary.optString("extract")
                if (extract.isNotBlank()) {
                    if (lines.isEmpty()) lines += clip(extract, 360)
                    facts.put(JSONObject().put("source", "Wikipedia").put("title", summary.optString("title")).put("text", clip(extract, 700)))
                    links += Link("Wikipedia: ${summary.optString("title", key)}", "https://en.wikipedia.org/wiki/${enc(key)}")
                }
            }
        }
        // Recent headlines are live, so they help with "current" and "latest" questions even without a search key.
        val headlines = JSONArray()
        runCatching {
            parseNews(web.get("https://news.google.com/rss/search?q=${enc(q.take(120))}&hl=en-IN&gl=IN&ceid=IN:en")).take(4).forEach { h ->
                headlines.put(JSONObject().put("title", h.title).put("source", h.source).put("published", h.published))
                lines += clip(h.title, 110)
                links += Link("${h.source.ifBlank { "News" }}: ${clip(h.title, 50)}", h.link)
            }
        }
        if (facts.length() == 0 && headlines.length() == 0) throw ReplyFailure("I couldn't find that without a web search key. Add one in Settings for live results.")
        val payload = JSONObject().put("query", q).put("results", facts).put("recent_headlines", headlines)
            .put("note", "No web search key is set. Encyclopedia results may not be current. Headlines are recent. Say plainly what is and is not confirmed.")
        return info("Web search (limited)", q, lines.take(5) + "Add a search key in Settings for live web results.", links.take(6), payload)
    }

    suspend fun readPage(url: String): Info {
        val address = need(url, "a link")
        if (!safeUrl(address)) throw ReplyFailure("I can only open public https links.")
        val text = pageText(web.get(address))
        if (text.length < 40) throw ReplyFailure("I couldn't read any text on that page.")
        val host = address.substringAfter("://").substringBefore('/')
        val payload = JSONObject().put("url", address).put("text", clip(text, 6000))
        return info("Page", host, listOf(clip(text, 360)), listOf(Link(host, address)), payload)
    }

    fun pageText(html: String): String = html
        .replace(Regex("(?is)<(script|style|noscript|svg|head)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?s)<[^>]+>"), " ")
        .let(::unescapeXml)
        .replace(Regex("&nbsp;"), " ")
        .replace(Regex("\\s+"), " ").trim()

    suspend fun time(name: String): Info {
        val query = need(name, "a place")
        val zone = if (runCatching { ZoneId.of(query) }.isSuccess) ZoneId.of(query)
        else ZoneId.of(place(query).optString("timezone").ifBlank { throw ReplyFailure("I don't know the time zone there.") })
        val moment = now().withZoneSameInstant(zone)
        val text = moment.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm", Locale.ENGLISH))
        val payload = JSONObject().put("place", query).put("zone", zone.id).put("local_time", text)
        return info("Time", query, listOf("$text (${zone.id})"), emptyList(), payload)
    }
}
