package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.nicehttp.JsonAsString
import java.security.MessageDigest

class MovieBox : MainAPI() {
    override var mainUrl = "https://themoviebox.org"
    private val apiBase = "https://h5-api.aoneroom.com"

    override var name = "BoxMovie"
    override val hasMainPage = true
    override var lang = "id"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)

    private var bearerToken: String? = null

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

    // subjectType MovieBox: 1 = film, 2 = serial TV (3 tetap dianggap serial).
    // Anime hanya kalau genrenya memang memuat "anime".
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

    // ===== Filter konten dewasa =====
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

    // ===== Pemeran dari MovieBox =====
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

    // ===== TMDB: poster, backdrop, sinopsis, pemeran, episode, trailer =====
    private val tmdbKey = "bc59de3222af3265a193c3102629ec69"
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbImg = "https://image.tmdb.org/t/p"

    private data class TmdbInfo(
        val id: Int,
        val isTv: Boolean,
        val title: String?,
        val overview: String?,
        val poster: String?,
        val backdrop: String?
    )

    private data class TmdbEp(
        val name: String?,
        val still: String?,
        val overview: String?,
        val runtime: Int?
    )

    private val tmdbCache = mutableMapOf<String, TmdbInfo>() // hanya hasil yang berhasil

    private fun cleanTitle(t: String) = t
        .replace(Regex("\\s*[\\(\\[][^)\\]]*[)\\]]\\s*"), " ")
        .replace(Regex("(?i)\\b(season|musim|part)\\s*\\d+(\\s*[-–~&,]\\s*\\d+)*\\b"), " ")
        .replace(Regex("(?i)\\bs\\d{1,2}(\\s*[-–~&,]\\s*s?\\d{1,2})*\\b"), " ")
        .replace(Regex("(?i)\\b(eps?|episode)\\s*\\d+(\\s*[-–~]\\s*\\d+)?\\b"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun normalize(s: String) = s.lowercase()
        .replace(Regex("[^a-z0-9 ]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    // Varian judul. Urutan pertama = judul lengkap (paling dipercaya).
    private fun titleVariants(t: String): List<String> {
        val base = cleanTitle(t)
        val noSeries = base
            .replace(Regex("(?i)[:\\-]?\\s*the series\\b"), "")
            .replace(Regex("(?i)\\bseason\\s*\\d+\\b"), "")
            .replace(Regex("(?i)\\bseries\\b"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        val beforeColon = base.substringBefore(":").trim()
        return listOf(base, noSeries, beforeColon).filter { it.length >= 2 }.distinct()
    }

    private val articles = setOf("the", "a", "an")

    private fun looseTokens(s: String): List<String> =
        normalize(s).split(" ").filter { it.isNotBlank() && it !in articles }

    // Skor kecocokan judul: 0 = tidak cocok
    private fun titleScore(candidate: String, variants: List<String>): Double {
        val c = looseTokens(candidate)
        if (c.isEmpty()) return 0.0
        var best = 0.0
        variants.forEachIndexed { i, v ->
            val vt = looseTokens(v)
            if (vt.isEmpty()) return@forEachIndexed
            val s = when {
                vt == c -> if (i == 0) 3.0 else 2.5
                vt.size >= 2 && c.size >= 2 -> {
                    val small = if (vt.size <= c.size) vt else c
                    val big = if (vt.size <= c.size) c else vt
                    if (big.containsAll(small) && small.size.toDouble() / big.size >= 0.75) 1.0 else 0.0
                }
                else -> 0.0
            }
            if (s > best) best = s
        }
        return best
    }

    private suspend fun tmdbSearch(
        kind: String, query: String, year: Int?
    ): List<Map<*, *>> {
        return try {
            val params = mutableMapOf(
                "api_key" to tmdbKey,
                "query" to query,
                "language" to "id-ID"
            )
            if (year != null) {
                params[if (kind == "tv") "first_air_date_year" else "year"] = year.toString()
            }
            val raw = app.get("$tmdbApi/search/$kind", params = params).text
            (tryParseJson<Map<String, Any?>>(raw)?.get("results") as? List<*>)
                ?.mapNotNull { it as? Map<*, *> }
                .orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun tmdbFind(title: String, year: Int?, preferTv: Boolean): TmdbInfo? {
        if (tmdbKey.isBlank() || tmdbKey.startsWith("ISI_")) return null
        val cacheKey = "$preferTv|${normalize(cleanTitle(title))}|$year"
        tmdbCache[cacheKey]?.let { return it }

        val variants = titleVariants(title)
        val kinds = if (preferTv) listOf("tv", "movie") else listOf("movie", "tv")
        var bestScore = 0.0
        var best: Pair<String, Map<*, *>>? = null

        for (kind in kinds) {
            val seen = HashSet<Int>()
            for (q in variants) {
                val results = tmdbSearch(kind, q, null) +
                    (if (year != null) tmdbSearch(kind, q, year) else emptyList())
                for (r in results) {
                    val id = toInt(r["id"]) ?: continue
                    if (!seen.add(id)) continue
                    val names = listOf("title", "name", "original_title", "original_name")
                        .mapNotNull { r[it]?.toString() }
                    val ts = names.maxOfOrNull { titleScore(it, variants) } ?: 0.0
                    if (ts <= 0.0) continue

                    val ry = (r["release_date"] ?: r["first_air_date"])
                        ?.toString()?.take(4)?.toIntOrNull()
                    val yearBonus = when {
                        year == null || ry == null -> 0.0
                        ry == year -> 0.4
                        kotlin.math.abs(ry - year) == 1 -> 0.2
                        else -> -0.15
                    }
                    val typeBonus = if ((kind == "tv") == preferTv) 0.8 else 0.0
                    val pop = ((r["popularity"] as? Number)?.toDouble() ?: 0.0)
                        .coerceAtMost(100.0) / 1000.0
                    val score = ts + yearBonus + typeBonus + pop
                    if (score > bestScore) {
                        bestScore = score
                        best = kind to r
                    }
                }
            }
            if (bestScore >= 3.6) break // sudah sangat cocok
        }

        val chosen = best ?: return null
        val (kind, r) = chosen
        val id = toInt(r["id"]) ?: return null
        val info = TmdbInfo(
            id = id,
            isTv = kind == "tv",
            title = (r["title"] ?: r["name"])?.toString(),
            overview = r["overview"]?.toString()?.takeIf { it.isNotBlank() },
            poster = (r["poster_path"] as? String)?.let { "$tmdbImg/w500$it" },
            backdrop = (r["backdrop_path"] as? String)?.let { "$tmdbImg/w1280$it" }
        )
        tmdbCache[cacheKey] = info
        return info
    }
    
    private suspend fun tmdbCast(id: Int, isTv: Boolean): List<ActorData> {
        return try {
            val raw = app.get(
                "$tmdbApi/${if (isTv) "tv" else "movie"}/$id/credits",
                params = mapOf("api_key" to tmdbKey, "language" to "id-ID")
            ).text
            val cast = tryParseJson<Map<String, Any?>>(raw)?.get("cast") as? List<*>
            cast.orEmpty().mapNotNull { it as? Map<*, *> }.take(20).mapNotNull { c ->
                val n = c["name"]?.toString()?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val img = (c["profile_path"] as? String)?.let { "$tmdbImg/w185$it" }
                val role = c["character"]?.toString()?.takeIf { it.isNotBlank() }
                ActorData(Actor(n, img), roleString = role)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun tmdbSeasonRaw(tvId: Int, season: Int, lang: String): Map<Int, TmdbEp> {
        return try {
            val raw = app.get(
                "$tmdbApi/tv/$tvId/season/$season",
                params = mapOf("api_key" to tmdbKey, "language" to lang)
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

    // Bahasa Indonesia dulu; kalau gambar atau nama kosong, lengkapi dari bahasa Inggris
    private suspend fun tmdbSeason(tvId: Int, season: Int): Map<Int, TmdbEp> {
        val idMap = tmdbSeasonRaw(tvId, season, "id-ID")
        val incomplete = idMap.isEmpty() || idMap.values.any { it.still == null || it.name == null }
        if (!incomplete) return idMap
        val enMap = tmdbSeasonRaw(tvId, season, "en-US")
        if (enMap.isEmpty()) return idMap
        return (idMap.keys + enMap.keys).associateWith { k ->
            val a = idMap[k]
            val b = enMap[k]
            TmdbEp(
                name = a?.name ?: b?.name,
                still = a?.still ?: b?.still,
                overview = a?.overview ?: b?.overview,
                runtime = a?.runtime ?: b?.runtime
            )
        }
    }

    // Trailer: video YouTube resmi dari TMDB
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

    // ===== Rekomendasi: hanya dari MovieBox =====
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
        val list = data["subjectList"] as? List<*> ?: return emptyList()
        return list.mapNotNull { it as? Map<String, Any?> }
    }

    private fun toSearchResponseFromSubject(s: Map<String, Any?>): SearchResponse? {
        // Saring konten dewasa di satu pintu untuk beranda, pencarian, dan rekomendasi
        if (isAdultSubject(s)) return null

        val path = s["detailPath"]?.toString()?.ifBlank { null } ?: return null
        val title = s["title"]?.toString()?.ifBlank { null } ?: return null
        val subjectType = toInt(s["subjectType"])
        val tvType = toTvType(subjectType, s["genre"]?.toString())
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
        val rankingId = request.data
        val raw = apiGetWithToken("/wefeed-h5api-bff/ranking-list/content?id=$rankingId&page=$page&perPage=12")
        val items = toSubjectList(raw)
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

        val pools = mainPage.flatMap { (_, id) ->
            val r = apiGetWithToken("/wefeed-h5api-bff/ranking-list/content?id=$id&page=1&perPage=20")
            toSubjectList(r)
        }

        return pools
            .distinctBy { it["detailPath"]?.toString() }
            .filter { (it["title"]?.toString() ?: "").contains(query, ignoreCase = true) }
            .mapNotNull { toSearchResponseFromSubject(it) }
    }

    override suspend fun load(url: String): LoadResponse {
        val detailPath = detailPathFromUrl(url)
        val raw = apiGetWithToken("/wefeed-h5api-bff/detail?detailPath=$detailPath")

        val root = tryParseJson<Map<String, Any?>>(raw) ?: throw ErrorLoadingException("Invalid detail response")
        val data = root["data"] as? Map<*, *> ?: throw ErrorLoadingException("Missing data")
        val subject = data["subject"] as? Map<*, *> ?: throw ErrorLoadingException("Missing subject")
        val resource = data["resource"] as? Map<*, *>

        val title = subject["title"]?.toString() ?: throw ErrorLoadingException("Title not found")
        val subjectId = subject["subjectId"]?.toString().orEmpty()
        val tvType = toTvType(toInt(subject["subjectType"]), subject["genre"]?.toString())
        val imdbRating = subject["imdbRatingValue"]?.toString()?.toDoubleOrNull()
        val plot = subject["description"]?.toString()
        val poster = (subject["cover"] as? Map<*, *>)?.get("url")?.toString()
        val tags = subject["genre"]?.toString()?.split(",")?.map { it.trim() }?.filter { it.isNotBlank() }.orEmpty()
        val year = subject["releaseDate"]?.toString()?.take(4)?.toIntOrNull()
        val dubs = (subject["dubs"] as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()

        val actorList = parseActors(data, subject)

        val seasons = (resource?.get("seasons") as? List<*>)
            ?.mapNotNull { it as? Map<*, *> }
            .orEmpty()

        val isSeriesLike = seasons.isNotEmpty() && (toInt(seasons.first()["maxEp"]) ?: 0) > 1

        // TMDB: poster, backdrop, sinopsis cadangan, pemeran cadangan, trailer
        val tmdb = tmdbFind(title, year, isSeriesLike || tvType != TvType.Movie)
        val finalPoster = tmdb?.poster ?: poster
        val finalBackdrop = tmdb?.backdrop
        val finalPlot = plot?.takeIf { it.isNotBlank() } ?: tmdb?.overview
        val finalActors = actorList.ifEmpty {
            if (tmdb != null) tmdbCast(tmdb.id, tmdb.isTv) else emptyList()
        }
        val trailerUrl = if (tmdb != null) tmdbTrailer(tmdb.id, tmdb.isTv) else null

        // Rekomendasi: hanya dari MovieBox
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

                val tmdbEps = if (tmdb != null && tmdb.isTv) tmdbSeason(tmdb.id, seasonNo) else emptyMap()

                eps.forEach { ep ->
                    val t = tmdbEps[ep]
                    episodes.add(newEpisode("$mainUrl/moviesDetail/$detailPath?sid=$dubSubjectId&se=$seasonNo&ep=$ep") {
                        this.season = seasonNo
                        this.episode = ep
                        this.name = t?.name ?: "Episode $ep"
                        this.posterUrl = t?.still ?: finalBackdrop ?: finalPoster
                        this.description = t?.overview
                        this.runTime = t?.runtime
                    })
                }
            }

            val seriesType = if (tvType == TvType.Anime) TvType.Anime else TvType.TvSeries
            return newTvSeriesLoadResponse(title, url, seriesType, episodes) {
                this.posterUrl = finalPoster
                this.backgroundPosterUrl = finalBackdrop
                this.plot = finalPlot
                this.tags = tags
                this.year = year
                this.score = Score.from10(imdbRating)
                this.actors = finalActors
                this.recommendations = recs
                addTrailer(trailerUrl)
            }
        }

        val firstSeason = seasons.firstOrNull()
        val defaultSe = toInt(firstSeason?.get("se")) ?: 0
        val defaultEp = if ((toInt(firstSeason?.get("maxEp")) ?: 0) >= 1) 1 else 0

        return newMovieLoadResponse(title, url, tvType, "$mainUrl/movies/$detailPath?id=$subjectId&type=/movie/detail&detailSe=$defaultSe&detailEp=$defaultEp&lang=en") {
            this.posterUrl = finalPoster
            this.backgroundPosterUrl = finalBackdrop
            this.plot = finalPlot
            this.tags = tags
            this.year = year
            this.score = Score.from10(imdbRating)
            this.actors = finalActors
            this.recommendations = recs
            addTrailer(trailerUrl)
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

        val detRaw = apiGetWithToken("/wefeed-h5api-bff/detail?detailPath=$detailPath")
        val detRoot = tryParseJson<Map<String, Any?>>(detRaw)
        val detData = detRoot?.get("data") as? Map<*, *>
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

                val playRaw = app.get(
                    "$apiBase/wefeed-h5api-bff/subject/play?subjectId=$dubId&se=$curSe&ep=$curEp&detailPath=$detailPath&streamSignType=0",
                    headers = headers
                ).text

                val playRoot = tryParseJson<Map<String, Any?>>(playRaw) ?: continue
                val playData = playRoot["data"] as? Map<*, *> ?: continue
                val hasResource = playData["hasResource"] as? Boolean ?: false
                if (!hasResource) continue

                val streams = (playData["streams"] as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
                val hls = (playData["hls"] as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
                val dash = (playData["dash"] as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
                val all = streams + hls + dash
                if (all.isEmpty()) continue

                all.forEach { item ->
                    val u = item["url"]?.toString()?.takeIf { it.startsWith("http") } ?: return@forEach
                    val res = item["resolutions"]?.toString()
                    val streamId = item["id"]?.toString()?.takeIf { it.isNotBlank() }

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

                    if (streamId != null) {
                        val capRaw = app.get(
                            "$apiBase/wefeed-h5api-bff/subject/caption?format=MP4&id=$streamId&subjectId=$dubId&detailPath=$detailPath",
                            headers = headers
                        ).text
                        val capRoot = tryParseJson<Map<String, Any?>>(capRaw)
                        val capData = capRoot?.get("data") as? Map<*, *>
                        val captions = capData?.get("captions") as? List<*>
                        captions?.forEach { cap ->
                            val capMap = cap as? Map<*, *> ?: return@forEach
                            val capUrl = capMap["url"]?.toString()?.takeIf { it.isNotBlank() } ?: return@forEach
                            val capLang = capMap["lanName"]?.toString() ?: capMap["lan"]?.toString() ?: "Unknown"
                            subtitleCallback(SubtitleFile(capLang, capUrl))
                        }
                    }
                }

                if (found) break
            }
        }

        return found
    }
}
