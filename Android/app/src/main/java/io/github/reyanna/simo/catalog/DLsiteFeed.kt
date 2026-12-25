package io.github.reyanna.simo.catalog

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.net.URI
import java.security.MessageDigest
import java.text.Normalizer
import java.time.*

internal fun String.fingerprint() = MessageDigest.getInstance("SHA-256").digest(toByteArray())
    .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

@Serializable
data class Purchase(val code: String, val title: String, val circle: String? = null, val voices: List<String> = emptyList(),
    val cover: String? = null, val purchased: Long? = null, val released: Long? = null, val updated: Long? = null,
    val maker: String? = null, val type: String? = null) {
    val confirmed get() = title.isNotBlank() && CatalogIdentity.code(title) != code
}
@Serializable
data class Receipts(val account: String, val entries: List<Purchase>, val synced: Long = System.currentTimeMillis()) {
    val verified by lazy { entries.filter { it.confirmed }.associateBy { it.code } }
}

object CatalogIdentity {
    private val exact = Regex("[A-Z]{2}[0-9]{6,12}")
    private val token = Regex("(?<![A-Z0-9])(?:RJ|BJ|VJ)[0-9]{6,12}(?![0-9])")
    fun normal(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).trim().uppercase()
    fun code(s: String?) = s?.let(::normal)?.takeIf(exact::matches)
    fun inName(s: String) = token.findAll(normal(s)).map { it.value }.distinct().toList()
    fun unique(s: String) = inName(s).singleOrNull()
    fun cover(raw: String?): String? = runCatching {
        val text = raw?.trim()?.takeIf { it.length in 1..2048 } ?: return null
        val url = URI(if (text.startsWith("//")) "https:$text" else text)
        val host = url.host?.lowercase() ?: return null
        val path = url.rawPath
        if (url.scheme != "https" || url.userInfo != null || url.port != -1 || url.fragment != null ||
            host !in setOf("img.dlsite.jp","img.dlsite.com","img.dlsite.co.jp") ||
            !(path.startsWith("/modpub/") || path.startsWith("/resize/images2/work/")) ||
            path.substringAfterLast('.').lowercase() !in setOf("jpg","jpeg","png","webp") ||
            url.path.split('/').any { it == ".." || it == "." || '\\' in it }) return null
        "https://$host$path"
    }.getOrNull()
    fun browserUrl(text: String, main: Boolean) = runCatching {
        val uri = URI(text)
        uri.scheme == "https" && uri.userInfo == null && uri.port == -1 &&
            (uri.host?.lowercase() in setOf("www.dlsite.com","play.dlsite.com","login.dlsite.com") ||
                (!main && uri.host == "challenges.cloudflare.com"))
    }.getOrDefault(false)
}

class CatalogProblem(val label: String) : Exception(label)

object DLsiteFeed {
    const val LIMIT = 32 * 1024 * 1024
    enum class Endpoint(val path: String) {
        AUTH("/api/authorize"), COUNT("/api/v4/content/count?last=0"),
        SALES("/api/v4/content/sales?last=0"), WORKS("/api/v4/content/works")
    }
    private fun JsonElement?.plain() = (this as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() && it.length <= 4096 }
    private fun JsonElement?.name(): String? {
        if (this !is JsonObject) return plain()
        return (listOf("ja_JP","ja","zh_CN","zh_TW","en_US") + keys.sorted()).firstNotNullOfOrNull { get(it).plain() }
    }
    private fun JsonElement?.date(): Long? {
        val s = plain() ?: return null
        s.toLongOrNull()?.takeIf { it in 1..32503680000000L }?.let { return if (it < 100000000000L) it*1000 else it }
        val iso = s.replace(' ','T')
        return runCatching { OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(iso).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDate.parse(s).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
    }
    private fun identity(response: JsonElement): String {
        val id = (response as? JsonObject)?.get("customer_id").plain()?.takeIf { it.length <= 200 && it != "0" }
            ?: throw CatalogProblem("登录已过期，请重新登录")
        return "dlsite-" + id.fingerprint()
    }
    private fun partial(): Nothing = throw CatalogProblem("购买记录不完整，已保留上次同步结果")
    private fun id(v: JsonElement?) = CatalogIdentity.code(v.plain()) ?: partial()
    suspend fun sync(previous: Receipts?, fetch: suspend (Endpoint, List<String>) -> JsonElement,
                     progress: (Int,Int) -> Unit = { _,_ -> }): Receipts {
        val account = identity(fetch(Endpoint.AUTH, emptyList()))
        if (previous != null && previous.account != account && previous.account != "offline")
            throw CatalogProblem("当前账号已变化，请先断开旧账号")
        val count = fetch(Endpoint.COUNT, emptyList()) as? JsonObject ?: partial()
        val total = count["user"].plain()?.toIntOrNull() ?: partial()
        val limit = (count["page_limit"].plain()?.toIntOrNull() ?: 50).coerceIn(1,100)
        val sales = fetch(Endpoint.SALES, emptyList()) as? JsonArray ?: partial()
        if (total < 0 || sales.size !in total..250000 || (sales.isEmpty() && previous?.entries?.isNotEmpty() == true)) partial()
        val dates = linkedMapOf<String,Long?>()
        for (sale in sales) {
            val row = sale as? JsonObject ?: partial()
            val code = id(row["workno"])
            dates[code] = listOfNotNull(dates[code],row["sales_date"].date()).maxOrNull()
        }
        val prior = previous?.takeIf { it.account==account }?.entries.orEmpty().associateBy { it.code }
        val result = ArrayList<Purchase>(dates.size)
        progress(0,dates.size)
        for (ids in dates.keys.chunked(limit)) {
            val works = (fetch(Endpoint.WORKS,ids) as? JsonObject)?.get("works") as? JsonArray ?: partial()
            val map = works.filterIsInstance<JsonObject>().associateBy { CatalogIdentity.code(it["workno"].plain()) }
            for (code in ids) {
                val row = map[code]
                val old = prior[code] ?: Purchase(code,code)
                val maker = (row?.get("original_maker") as? JsonObject) ?: (row?.get("maker") as? JsonObject)
                val image = row?.get("images") as? JsonObject
                val actors = (row?.get("tags") as? JsonArray)?.filterIsInstance<JsonObject>()
                    ?.filter { it["classification"].plain()=="voice_by" }?.mapNotNull { it["name"].name() }?.distinct().orEmpty()
                result += Purchase(code, row?.get("name").name()?.takeIf { CatalogIdentity.code(it)!=code } ?: old.title,
                    maker?.get("name").name() ?: old.circle, actors.ifEmpty { old.voices },
                    CatalogIdentity.cover(image?.get("main").plain()) ?: CatalogIdentity.cover(image?.get("thumb").plain()) ?: old.cover,
                    dates[code] ?: old.purchased, row?.get("release_date").date() ?: old.released,
                    row?.get("last_release_date").date() ?: old.updated, maker?.get("id").plain() ?: old.maker,
                    row?.get("work_type").plain() ?: old.type)
            }
            progress(result.size,dates.size)
        }
        if (identity(fetch(Endpoint.AUTH, emptyList())) != account) throw CatalogProblem("同步期间账号发生变化，已保留原记录")
        return Receipts(account,result)
    }

    fun offline(bytes: ByteArray): Receipts {
        require(bytes.size <= LIMIT)
        val list = Json.parseToJsonElement(bytes.decodeToString()).jsonObject.getValue("purchases").jsonArray
        val seen = hashSetOf<String>()
        require(list.size in 1..100000)
        return Receipts("offline",list.map { item ->
            val row = item.jsonObject
            val key = id(row["rjCode"])
            require(seen.add(key))
            val actors = row["actors"]?.takeUnless { it is JsonNull }?.jsonArray.orEmpty()
            require(actors.size<=256)
            Purchase(key, requireNotNull(row["title"].plain()),row["circle"].plain(),actors.mapNotNull { it.plain() }.distinct(),
                purchased=row["purchasedAt"].date(),released=row["releasedAt"].date(),updated=row["updatedAt"].date())
        })
    }
    fun enrich(old: Purchase, response: JsonElement): Purchase {
        val row = (response as? JsonArray)?.filterIsInstance<JsonObject>()?.firstOrNull {
            CatalogIdentity.code(it["workno"].plain()) == old.code
        } ?: return old
        val images = row["image_main"]
        val maker = (row["creaters"] ?: row["creators"]) as? JsonObject
        val actors = ((maker?.get("voice_by") ?: row["voice_by"]) as? JsonArray)?.filterIsInstance<JsonObject>()
            ?.mapNotNull { it["name"].plain() }?.distinct().orEmpty()
        return old.copy(title = if(old.confirmed) old.title else row["work_name"].plain() ?: old.title,
            voices=old.voices.ifEmpty { actors },circle=old.circle ?: row["maker_name"].plain(),
            cover=old.cover ?: CatalogIdentity.cover((images as? JsonObject)?.get("url").plain() ?: images.plain())
                ?: CatalogIdentity.cover(row["image_thumb"].plain()),maker=old.maker ?: row["maker_id"].plain(),
            released=old.released ?: row["regist_date"].date(),updated=old.updated ?: row["update_date"].date())
    }
}
