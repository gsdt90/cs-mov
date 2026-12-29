package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer // BARU
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.nicehttp.JsonAsString
import java.security.MessageDigest

class MovieBox : MainAPI() {
    override var mainUrl = "https://themoviebox.org"
    private val apiBase = "https://h5-api.aoneroom.com"
    private val playApiBase = "https://h5.aoneroom.com"

    override var name = "MovieBox"
    override val hasMainPage = true
    override var lang = "id"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)

    private var bearerToken: String? = null

    // "rank:<id>" = a curated ranking list from the site's home page.
    // "filter:<tabId>|<country>|<genre>|<sort>|<year>|<subjectTypes>" = the site's category filter
    // (tabId 2 = movies, 5 = series). "Latest" sorts by release date; "Drama"/"Anime" genres keep
    // out the short clips that otherwise flood the newest items. Year "now" = the current year.
    override val mainPage = mainPageOf(
        "872031290915189720" to "Trending",
        "8821254238245470240" to "Trending Movies",
        "4809349160627587984" to "Trending Drama",
        "6528093688173053896" to "Trending Indonesian Movies",
        "5283462032510044280" to "Trending Indonesian Drama💗",
        "4380734070238626200" to "K-Drama: New Release\t",
        "7749480172839487888" to "Comedy Family",
        "4019055174353407000" to "Recently Added",
        "1469286917119311888" to "Tren Barat",
        "8624142774394406504" to "Trending C-Drama",
        "5848753831881965888" to "Indonesian Horror Stories 💀",
        "3770510954220470720" to "Waktu Bersama Keluarga",
        "5549742004948601072" to "Drama Dubbing Indonesia",
        "7132534597631837112" to "Film Anime Penuh Jiwa Anak",
        "567783349092340776" to "🔥Hot Short TV",
        "5863917898430924656" to "Action & Crime 👊",
        "7267828779190834440" to "100% CINTA 💗"
    )


    private val baseHeaders = mapOf(
        "Accept" to "application/json",
        "User-Agent" to USER_AGENT,
        "X-Client-Info" to "{\"timezone\":\"Asia/Jakarta\"}"
    )

    private fun clientTimeToken(): String {
        val ts = (System.currentTimeMillis() / 1000).toInt()
        val rev = ts.toString().reversed()
        val md5 = MessageDigest.getInstance("MD5").digest(rev.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return "$ts,$md5"
    }

    private suspend fun apiGet(path: String): String {
        return app.get("$apiBase$path", headers = baseHeaders).text
    }

    private suspend fun apiPost(path: String, data: String): String {
        val headers = baseHeaders + mapOf(
            "Content-Type" to "application/json",
            "Authorization" to "",
            "X-Request-Lang" to "en",
            "X-Client-Token" to clientTimeToken()
        )
        return app.post("$apiBase$path", json = JsonAsString(data), headers = headers, referer = "$mainUrl/").text ?: ""
    }

    private suspend fun getBearerToken(): String {
        bearerToken?.let { return it }
        val headers = baseHeaders + mapOf(
            "Authorization" to "",
            "X-Request-Lang" to "en",
            "X-Client-Token" to clientTimeToken()
        )
        val resp = app.get("$apiBase/wefeed-h5api-bff/home?host=themoviebox.org", headers = headers, referer = "$mainUrl/")
        val xUser = resp.headers["x-user"] ?: ""
        val token = tryParseJson<Map<String, Any?>>(xUser)?.get("token")?.toString()
        if (!token.isNullOrBlank()) {
            bearerToken = token
        }
        return bearerToken ?: ""
    }

    private suspend fun apiGetWithToken(path: String): String {
        val headers = baseHeaders + mapOf(
            "Authorization" to "",
            "X-Request-Lang" to "en",
            "X-Client-Token" to clientTimeToken()
        )
        return app.get("$apiBase$path", headers = headers, referer = "$mainUrl/").text
    }

    private suspend fun tokenGet(path: String): String {
        return app.get("$mainUrl$path", headers = baseHeaders).text
    }

    private fun detailPathFromUrl(url: String): String {
        return url.substringBefore("?").substringAfterLast("/")
    }

    // BARU: subjectType 1 = film, 2/3 = serial. Anime hanya kalau genrenya memuat "anime".
    private fun toTvType(subjectType: Int?, genre: String? = null): TvType {
        val isAnime = genre?.contains("anime", ignoreCase = true) == true
        return when (subjectType) {
            2, 3 -> if (isAnime) TvType.Anime else TvType.TvSeries
            else -> TvType.Movie
        }
    }

    private fun toInt(v: Any?): Int? = when (v) {
        is Int -> v
        is Long -> v.toInt()
        is Double -> v.toInt()
        is Float -> v.toInt()
        is String -> v.toIntOrNull()
        else -> null
    }

    // ===== BARU: filter konten dewasa =====
    private val blockedGenres = setOf(
        "adult", "erotic", "erotica", "18+", "sex", "porn", "hentai"
    )

    private val blockedTitleRegex = Regex(
        "(?i)(?<!\\w)(18\\+|xxx|erotic|erotica|porn|bokep)(?!\\w)"
    )

    private fun isAdultSubject(s: Map<*, *>): Boolean {
        val genres = s["genre"]?.toString()
            ?.split(",")
            ?.map { it.trim().lowercase() }
            .orEmpty()
        if (genres.any { it in blockedGenres }) return true
        val title = s["title"]?.toString().orEmpty()
        return blockedTitleRegex.containsMatchIn(title)
    }
    // ===== akhir filter dewasa =====

    // BARU: pemeran dari data detail MovieBox (nama field masih dugaan)
    private fun parseActors(vararg sources: Map<*, *>?): List<ActorData> {
        val raw = sources.firstNotNullOfOrNull { src ->
            listOf("stars", "staffList", "cast").firstNotNullOfOrNull { key ->
                (src?.get(key) as? List<*>)?.takeIf { it.isNotEmpty() }
            }
        } ?: return emptyList()

        return raw
            .mapNotNull { it as? Map<*, *> }
            .mapNotNull { s ->
                val actorName = s["name"]?.toString()?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val image = (s["avatarUrl"] ?: s["avatar"] ?: s["image"])
                    ?.toString()?.takeIf { it.isNotBlank() }
                val role = (s["character"] ?: s["role"])
                    ?.toString()?.takeIf { it.isNotBlank() }
                ActorData(Actor(actorName, image), roleString = role)
            }
            .distinctBy { it.actor.name }
    }

    // ===== TMDB (poster, backdrop, thumbnail episode, trailer) =====
    private val tmdbKey = "bc59de3222af3265a193c3102629ec69"   // isi dengan kunci TMDB-mu
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbImg = "https://image.tmdb.org/t/p"

    private data class TmdbInfo(val id: Int, val poster: String?, val backdrop: String?)
    private data class TmdbEp(
        val name: String?,
        val still: String?,
        val overview: String?,
        val runtime: Int?
    )

    private val tmdbCache = mutableMapOf<String, TmdbInfo>() // hanya hasil yang berhasil

    // Buang tanda kurung, "S1-S2", "Season 1-2", "Part 1", "Eps 1-12"
    private fun cleanTitle(t: String) = t
        .replace(Regex("\\s*[\\(\\[][^)\\]]*[)\\]]\\s*"), " ")
        .replace(Regex("(?i)\\b(season|musim|part)\\s*\\d+(\\s*[-–~&,]\\s*\\d+)*\\b"), " ")
        .replace(Regex("(?i)\\bs\\d{1,2}(\\s*[-–~&,]\\s*s?\\d{1,2})*\\b"), " ")
        .replace(Regex("(?i)\\b(eps?|episode)\\s*\\d+(\\s*[-–~]\\s*\\d+)?\\b"), " ")
        .replace(Regex("\\s+"), " ")
        .trim { it.isWhitespace() || it in "-–:,|" }

    // Varian tanpa kata "The Series" / "Series"
    private fun stripSeriesWords(t: String) = t
        .replace(Regex("(?i)[:\\-]?\\s*the series\\b"), "")
        .replace(Regex("(?i)\\bseries\\b"), "")
        .replace(Regex("\\s+"), " ")
        .trim { it.isWhitespace() || it in "-–:,|" }

    private fun normalize(s: String) = s.lowercase()
        .replace(Regex("[^a-z0-9 ]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    // Sama dengan normalize, tapi kata "the", "a", "an" diabaikan
    private fun loose(s: String) = normalize(s).split(" ")
        .filter { it.isNotBlank() && it !in setOf("the", "a", "an") }
        .joinToString(" ")

    private fun resultYear(r: Map<*, *>): Int? =
        (r["release_date"] ?: r["first_air_date"])?.toString()?.take(4)?.toIntOrNull()

    private suspend fun tmdbSearchList(isTv: Boolean, query: String, year: Int?): List<Map<*, *>> {
        return try {
            val params = mutableMapOf(
                "api_key" to tmdbKey,
                "query" to query,
                "language" to "id-ID"
            )
            if (year != null) params[if (isTv) "first_air_date_year" else "year"] = year.toString()
            val raw = app.get(
                "$tmdbApi/search/${if (isTv) "tv" else "movie"}",
                params = params
            ).text
            (tryParseJson<Map<String, Any?>>(raw)?.get("results") as? List<*>)
                ?.mapNotNull { it as? Map<*, *> }
                .orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
    }

    // Kalau ada nama yang persis sama di 8 hasil teratas, pilih itu. Kalau tidak, hasil pertama TMDB.
    private fun pickResult(results: List<Map<*, *>>, query: String, year: Int?): Map<*, *>? {
        if (results.isEmpty()) return null
        val target = loose(query)
        val exact = results.take(8).filter { r ->
            listOf("title", "name", "original_title", "original_name")
                .mapNotNull { r[it]?.toString() }
                .any { loose(it) == target }
        }
        if (exact.isNotEmpty()) {
            return exact.firstOrNull { resultYear(it) == year } ?: exact.first()
        }
        return results.first()
    }

    private suspend fun tmdbFind(title: String, year: Int?, isTv: Boolean): TmdbInfo? {
        if (tmdbKey.isBlank() || tmdbKey.startsWith("ISI_")) return null
        val q = cleanTitle(title)
        if (q.length < 2) return null
        val cacheKey = "$isTv|$q|$year"
        tmdbCache[cacheKey]?.let { return it }

        val queries = listOf(q, stripSeriesWords(q)).filter { it.length >= 2 }.distinct()
        var info: TmdbInfo? = null
        search@ for (query in queries) {
            for (y in listOf(year, null).distinct()) {
                val picked = pickResult(tmdbSearchList(isTv, query, y), query, year) ?: continue
                val id = toInt(picked["id"]) ?: continue
                info = TmdbInfo(
                    id,
                    (picked["poster_path"] as? String)?.let { "$tmdbImg/w500$it" },
                    (picked["backdrop_path"] as? String)?.let { "$tmdbImg/w1280$it" }
                )
                break@search
            }
        }
        info?.let { tmdbCache[cacheKey] = it }
        return info
    }

    private suspend fun tmdbSeason(tvId: Int, season: Int): Map<Int, TmdbEp> {
        return try {
            val raw = app.get(
                "$tmdbApi/tv/$tvId/season/$season",
                params = mapOf("api_key" to tmdbKey, "language" to "id-ID")
            ).text
            val eps = tryParseJson<Map<String, Any?>>(raw)?.get("episodes") as? List<*>
            eps.orEmpty().mapNotNull { e ->
                val m = e as? Map<*, *> ?: return@mapNotNull null
                val n = toInt(m["episode_number"]) ?: return@mapNotNull null
                n to TmdbEp(
                    name = m["name"]?.toString()?.takeIf { it.isNotBlank() },
                    still = (m["still_path"] as? String)?.let { "$tmdbImg/w300$it" },
                    overview = m["overview"]?.toString()?.takeIf { it.isNotBlank() },
                    runtime = toInt(m["runtime"])
                )
            }.toMap()
        } catch (_: Exception) {
            emptyMap()
        }
    }

    // Trailer YouTube dari TMDB
    private suspend fun tmdbTrailer(id: Int, isTv: Boolean): String? {
        return try {
            val raw = app.get(
                "$tmdbApi/${if (isTv) "tv" else "movie"}/$id/videos",
                params = mapOf("api_key" to tmdbKey)
            ).text
            val list = (tryParseJson<Map<String, Any?>>(raw)?.get("results") as? List<*>)
                ?.mapNotNull { it as? Map<*, *> }
                .orEmpty()
                .filter { it["site"] == "YouTube" && !it["key"]?.toString().isNullOrBlank() }
            val pick = list.firstOrNull { it["type"] == "Trailer" && it["official"] == true }
                ?: list.firstOrNull { it["type"] == "Trailer" }
                ?: list.firstOrNull { it["type"] == "Teaser" }
            pick?.get("key")?.toString()?.let { "https://www.youtube.com/watch?v=$it" }
        } catch (_: Exception) {
            null
        }
    }
    // ===== akhir TMDB =====

    // ===== BARU: rekomendasi dari MovieBox =====
    private suspend fun apiRecommendations(subjectId: String, selfPath: String): List<SearchResponse> {
        if (subjectId.isBlank()) return emptyList()
        return try {
            val raw = apiGetWithToken(
                "/wefeed-h5api-bff/subject/detail-rec?subjectId=$subjectId&page=1&perPage=12"
            )
            val data = tryParseJson<Map<String, Any?>>(raw)?.get("data") as? Map<*, *>
            val items = (data?.get("items") ?: data?.get("subjectList")) as? List<*>
            items.orEmpty()
                .mapNotNull { it as? Map<String, Any?> }
                .mapNotNull { toSearchResponseFromSubject(it) }
                .filter { !it.url.contains(selfPath) }
                .distinctBy { it.url }
        } catch (_: Exception) {
            emptyList()
        }
    }

    // Cadangan: kalau data detail MovieBox sendiri memuat daftar rekomendasi
    private fun recsFromDetail(data: Map<*, *>, subject: Map<*, *>, selfPath: String): List<SearchResponse> {
        for (src in listOf(data, subject)) {
            for (key in listOf("recommend", "recommends", "recommendList", "relatedList", "similar", "relate")) {
                val v = src[key]
                val raw = when (v) {
                    is List<*> -> v
                    is Map<*, *> -> (v["subjectList"] ?: v["items"] ?: v["list"]) as? List<*>
                    else -> null
                } ?: continue
                val res = raw.mapNotNull { it as? Map<String, Any?> }
                    .mapNotNull { toSearchResponseFromSubject(it) }
                    .filter { !it.url.contains(selfPath) }
                    .distinctBy { it.url }
                if (res.isNotEmpty()) return res
            }
        }
        return emptyList()
    }
    // ===== akhir rekomendasi =====

    private fun toSubjectList(raw: String): List<Map<String, Any?>> {
        val root = tryParseJson<Map<String, Any?>>(raw) ?: return emptyList()
        val data = root["data"] as? Map<*, *> ?: return emptyList()
        val list = (data["subjectList"] ?: data["items"]) as? List<*> ?: return emptyList()
        return list.mapNotNull { it as? Map<String, Any?> }
    }

    private fun toSearchResponseFromSubject(s: Map<String, Any?>): SearchResponse? {
        // BARU: saring konten dewasa di satu pintu untuk beranda, pencarian, dan rekomendasi
        if (isAdultSubject(s)) return null

        val path = s["detailPath"]?.toString()?.ifBlank { null } ?: return null
        val title = s["title"]?.toString()?.ifBlank { null } ?: return null
        val subjectType = toInt(s["subjectType"])
        val tvType = toTvType(subjectType, s["genre"]?.toString()) // BARU
        val cover = (s["cover"] as? Map<*, *>)?.get("url")?.toString()
        val imdbRating = s["imdbRatingValue"]?.toString()?.toDoubleOrNull()

        return when (tvType) {
            TvType.TvSeries -> newTvSeriesSearchResponse(title, "$mainUrl/moviesDetail/$path", TvType.TvSeries) {
                this.posterUrl = cover
                this.score = Score.from10(imdbRating)
            }
            TvType.Anime -> newAnimeSearchResponse(title, "$mainUrl/moviesDetail/$path", TvType.Anime) {
                this.posterUrl = cover
                this.score = Score.from10(imdbRating)
            }
            else -> newMovieSearchResponse(title, "$mainUrl/moviesDetail/$path", TvType.Movie) {
                this.posterUrl = cover
                this.score = Score.from10(imdbRating)
            }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val subjects = if (request.data.startsWith("filter:")) {
            val f = request.data.removePrefix("filter:").split("|")
            val (tabId, country, genre, sort, yearRaw) = f
            val types = f.getOrElse(5) { "1,2" }
            val year = if (yearRaw == "now") java.util.Calendar.getInstance().get(java.util.Calendar.YEAR).toString() else yearRaw
            val allowed = types.split(",").mapNotNull { it.trim().toIntOrNull() }.toSet()
            val body = """{"tabId":$tabId,"classify":"All","country":"$country","genre":"$genre","sort":"$sort","year":"$year","page":$page,"perPage":24}"""
            toSubjectList(apiPost("/wefeed-h5api-bff/subject/filter", body))
                .filter { toInt(it["subjectType"]) in allowed }
        } else {
            val rankingId = request.data.removePrefix("rank:")
            toSubjectList(apiGetWithToken("/wefeed-h5api-bff/ranking-list/content?id=$rankingId&page=$page&perPage=12"))
        }
        val items = subjects
            .mapNotNull { toSearchResponseFromSubject(it) }
            .distinctBy { it.url }

        return newHomePageResponse(request.name, items)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val token = getBearerToken()
        if (token.isNotBlank()) {
            val headers = baseHeaders + mapOf(
                "Content-Type" to "application/json",
                "Authorization" to "Bearer $token",
                "X-Request-Lang" to "en"
            )
            val allItems = mutableListOf<Map<String, Any?>>()
            var page = 1
            val maxPages = 10
            var hasMore = true

            while (page <= maxPages && hasMore) {
                val body = """{"keyword":"$query","page":$page,"perPage":28,"subjectType":0}"""
                val raw = app.post("$apiBase/wefeed-h5api-bff/subject/search", json = JsonAsString(body), headers = headers, referer = "$mainUrl/").text ?: ""
                val root = tryParseJson<Map<String, Any?>>(raw)
                val data = root?.get("data") as? Map<*, *> ?: break
                val pager = data["pager"] as? Map<*, *>
                hasMore = pager?.get("hasMore") as? Boolean ?: false
                val items = data["items"] as? List<*> ?: emptyList<Any>()
                if (items.isEmpty()) break
                allItems.addAll(items.mapNotNull { it as? Map<String, Any?> })
                page++
            }

            if (allItems.isNotEmpty()) {
                return allItems
                    .distinctBy { it["detailPath"]?.toString() }
                    .filter { it["detailPath"]?.toString()?.isNotBlank() == true }
                    .mapNotNull { toSearchResponseFromSubject(it) }
            }
        }

        val pools = mainPage.filter { it.data.startsWith("rank:") }.flatMap { page ->
            val r = apiGetWithToken("/wefeed-h5api-bff/ranking-list/content?id=${page.data.removePrefix("rank:")}&page=1&perPage=20")
            toSubjectList(r)
        }

        return pools
            .distinctBy { it["detailPath"]?.toString() }
            .filter { (it["title"]?.toString() ?: "").contains(query, ignoreCase = true) }
            .mapNotNull { toSearchResponseFromSubject(it) }
    }

    private suspend fun fetchDetailData(detailPath: String): Map<*, *>? {
        try {
            val raw = apiGetWithToken("/wefeed-h5api-bff/detail?detailPath=$detailPath")
            val data = tryParseJson<Map<String, Any?>>(raw)?.get("data") as? Map<*, *>
            if (data != null && data["subject"] is Map<*, *>) return data
        } catch (_: Exception) {}

        return try {
            val fallbackRaw = app.get(
                "$playApiBase/wefeed-h5-bff/web/subject/detail?detailPath=$detailPath",
                headers = baseHeaders + mapOf("Referer" to "https://123movienow.cc/")
            ).text
            val fallbackData = tryParseJson<Map<String, Any?>>(fallbackRaw)?.get("data") as? Map<*, *>
            if (fallbackData != null && fallbackData["subject"] is Map<*, *>) fallbackData else null
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val detailPath = detailPathFromUrl(url)
        val data = fetchDetailData(detailPath) ?: throw ErrorLoadingException("Missing data")
        val subject = data["subject"] as? Map<*, *> ?: throw ErrorLoadingException("Missing subject")
        val resource = data["resource"] as? Map<*, *>

        val title = subject["title"]?.toString() ?: throw ErrorLoadingException("Title not found")
        val subjectId = subject["subjectId"]?.toString().orEmpty()
        val tvType = toTvType(toInt(subject["subjectType"]), subject["genre"]?.toString()) // BARU
        val imdbRating = subject["imdbRatingValue"]?.toString()?.toDoubleOrNull()
        val plot = subject["description"]?.toString()
        val poster = (subject["cover"] as? Map<*, *>)?.get("url")?.toString()
        val tags = subject["genre"]?.toString()?.split(",")?.map { it.trim() }?.filter { it.isNotBlank() }.orEmpty()
        val year = subject["releaseDate"]?.toString()?.take(4)?.toIntOrNull()
        val dubs = (subject["dubs"] as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()

        // BARU: gambar lebar dari MovieBox kalau tersedia (nama field masih dugaan)
        val stillsUrl = (subject["stills"] as? Map<*, *>)?.get("url")?.toString()
            ?.takeIf { it.startsWith("http") }

        val actorList = parseActors(data, subject) // BARU

        val seasons = (resource?.get("seasons") as? List<*>)
            ?.mapNotNull { it as? Map<*, *> }
            .orEmpty()

        val isSeriesLike = seasons.isNotEmpty() && (toInt(seasons.first()["maxEp"]) ?: 0) > 1

        // BARU: TMDB (cadangan: gambar MovieBox, thumbnail tidak pernah kosong)
        val tmdb = tmdbFind(title, year, isSeriesLike)
        val finalPoster = tmdb?.poster ?: poster
        val finalBackdrop = tmdb?.backdrop ?: stillsUrl
        val episodeFallback = finalBackdrop ?: finalPoster

        // BARU: trailer dari TMDB, rekomendasi dari MovieBox
        val trailerUrl = if (tmdb != null) tmdbTrailer(tmdb.id, isSeriesLike) else null
        val recs = apiRecommendations(subjectId, detailPath)
            .ifEmpty { recsFromDetail(data, subject, detailPath) }

        if (isSeriesLike) {
            val episodes = mutableListOf<Episode>()

            val primaryDubs = dubs.filter { it["type"] as? Int == 5 || it["type"] as? Int == 0 }
            val primaryDub = primaryDubs.firstOrNull()
            val dubSubjectId = primaryDub?.get("subjectId")?.toString() ?: subjectId

            seasons.forEach { s ->
                val seasonNo = toInt(s["se"]) ?: return@forEach
                val allEp = s["allEp"]?.toString()
                val eps = if (!allEp.isNullOrBlank()) {
                    allEp.split(',').mapNotNull { it.trim().toIntOrNull() }
                } else {
                    val max = toInt(s["maxEp"]) ?: 0
                    (1..max).toList()
                }

                // BARU: data episode per musim dari TMDB
                val tmdbEps = if (tmdb != null) tmdbSeason(tmdb.id, seasonNo) else emptyMap()

                eps.forEach { ep ->
                    val t = tmdbEps[ep] // BARU
                    episodes.add(newEpisode("$mainUrl/moviesDetail/$detailPath?sid=$dubSubjectId&se=$seasonNo&ep=$ep") {
                        this.season = seasonNo
                        this.episode = ep
                        this.name = t?.name ?: "Episode $ep" // BARU
                        this.posterUrl = t?.still ?: episodeFallback // BARU
                        this.description = t?.overview // BARU
                        this.runTime = t?.runtime // BARU
                    })
                }
            }

            val seriesType = if (tvType == TvType.Anime) TvType.Anime else TvType.TvSeries // BARU
            return newTvSeriesLoadResponse(title, url, seriesType, episodes) {
                this.posterUrl = finalPoster // BARU
                this.backgroundPosterUrl = finalBackdrop // BARU
                this.plot = plot
                this.tags = tags
                this.year = year
                this.score = Score.from10(imdbRating)
                this.actors = actorList // BARU
                this.recommendations = recs // BARU
                addTrailer(trailerUrl) // BARU
            }
        }

        val firstSeason = seasons.firstOrNull()
        val defaultSe = toInt(firstSeason?.get("se")) ?: 0
        val defaultEp = if ((toInt(firstSeason?.get("maxEp")) ?: 0) >= 1) 1 else 0

        return newMovieLoadResponse(title, url, tvType, "$mainUrl/movies/$detailPath?id=$subjectId&type=/movie/detail&detailSe=$defaultSe&detailEp=$defaultEp&lang=en") {
            this.posterUrl = finalPoster // BARU
            this.backgroundPosterUrl = finalBackdrop // BARU
            this.plot = plot
            this.tags = tags
            this.year = year
            this.score = Score.from10(imdbRating)
            this.actors = actorList // BARU
            this.recommendations = recs // BARU
            addTrailer(trailerUrl) // BARU
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val detailPath = detailPathFromUrl(data)
        val sid = Regex("[?&](sid|id)=([^&]+)").find(data)?.groupValues?.getOrNull(2)
        var se = Regex("[?&](?:se|detailSe)=(\\d+)").find(data)?.groupValues?.getOrNull(1) ?: "0"
        var ep = Regex("[?&](?:ep|detailEp)=(\\d+)").find(data)?.groupValues?.getOrNull(1) ?: "0"

        val detData = fetchDetailData(detailPath)
        val detSubject = detData?.get("subject") as? Map<*, *>
        val detResource = detData?.get("resource") as? Map<*, *>

        val subjectId = if (!sid.isNullOrBlank()) sid else detSubject?.get("subjectId")?.toString().orEmpty()
        if (subjectId.isBlank()) return false

        if (se == "0" && ep == "0") {
            val rSeasons = (detResource?.get("seasons") as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
            val firstS = rSeasons.firstOrNull()
            if (firstS != null && (toInt(firstS["se"]) ?: 0) >= 1) {
                se = (toInt(firstS["se"]) ?: 1).toString()
                ep = if ((toInt(firstS["maxEp"]) ?: 0) >= 1) "1" else "0"
            }
        }

        val dubs = (detSubject?.get("dubs") as? List<*>)
            ?.mapNotNull { it as? Map<*, *> }
            .orEmpty()

        val allDubs = dubs.ifEmpty {
            listOf(mapOf<String, Any?>("subjectId" to subjectId, "lanName" to "Original"))
        }

        var found = false
        val seenSubs = mutableSetOf<String>()

        for (dub in allDubs) {
            val dubId = dub["subjectId"]?.toString() ?: continue
            val dubName = dub["lanName"]?.toString() ?: "Unknown"

            val tryConfigs = mutableListOf(Pair(se, ep))
            if (se == "0" && ep == "0") {
                tryConfigs.add(Pair("1", "1"))
            } else {
                tryConfigs.add(Pair("0", "0"))
            }

            for ((curSe, curEp) in tryConfigs) {
                val spaReferer = "https://123movienow.cc/spa/videoPlayPage/movies/$detailPath?id=$dubId&type=/movie/detail&detailSe=$curSe&detailEp=$curEp&lang=en"
                val headers = mapOf(
                    "Accept" to "application/json",
                    "User-Agent" to USER_AGENT,
                    "X-Client-Info" to "{\"timezone\":\"Asia/Jakarta\"}",
                    "X-Vip-Restrict" to "0",
                    "Referer" to spaReferer
                )

                val playRaw = try {
                    app.get(
                        "$playApiBase/wefeed-h5-bff/web/subject/play?subjectId=$dubId&se=$curSe&ep=$curEp&detail_path=$detailPath",
                        headers = headers
                    ).text
                } catch (_: Exception) {
                    continue
                }

                val playRoot = tryParseJson<Map<String, Any?>>(playRaw) ?: continue
                val playData = playRoot["data"] as? Map<*, *> ?: continue
                val hasResource = playData["hasResource"] as? Boolean ?: false
                if (!hasResource) continue

                val streams = (playData["streams"] as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
                val hls = (playData["hls"] as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
                val dash = (playData["dash"] as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
                val all = streams + hls + dash
                if (all.isEmpty()) continue

                var dubFound = false
                all.forEach { item ->
                    val u = item["url"]?.toString()?.takeIf { it.startsWith("http") } ?: return@forEach
                    val res = item["resolutions"]?.toString()

                    val label = if (dubs.isNotEmpty()) "$dubName ${res ?: "Auto"}" else "${res ?: "Auto"}"

                    val q = when {
                        (res ?: "").contains("1080") || u.contains("1080", true) -> Qualities.P1080.value
                        (res ?: "").contains("720") || u.contains("720", true) -> Qualities.P720.value
                        (res ?: "").contains("480") || u.contains("480", true) -> Qualities.P480.value
                        (res ?: "").contains("360") || u.contains("360", true) -> Qualities.P360.value
                        else -> Qualities.Unknown.value
                    }

                    callback(newExtractorLink(name, label, u) {
                        this.quality = q
                        this.referer = "https://123movienow.cc/"
                    })
                    found = true
                    dubFound = true
                }

                val captionStreamId = all.firstNotNullOfOrNull { it["id"]?.toString()?.takeIf { id -> id.isNotBlank() } }
                if (dubFound && captionStreamId != null) {
                    try {
                        val capRaw = app.get(
                            "$playApiBase/wefeed-h5-bff/web/subject/caption?format=MP4&id=$captionStreamId&subjectId=$dubId&detail_path=$detailPath",
                            headers = headers
                        ).text
                        val capRoot = tryParseJson<Map<String, Any?>>(capRaw)
                        val capData = capRoot?.get("data") as? Map<*, *>
                        val captions = capData?.get("captions") as? List<*>
                        captions?.forEach { cap ->
                            val capMap = cap as? Map<*, *> ?: return@forEach
                            val capUrl = capMap["url"]?.toString()?.takeIf { it.isNotBlank() } ?: return@forEach
                            val capLang = capMap["lanName"]?.toString() ?: capMap["lan"]?.toString() ?: "Unknown"
                            if (seenSubs.add(capUrl)) {
                                subtitleCallback(SubtitleFile(capLang, capUrl))
                            }
                        }
                    } catch (_: Exception) {}
                }

                if (dubFound) break
            }
        }

        return found
    }
}
