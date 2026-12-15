package com.babatts.overlay.ui

import androidx.annotation.RawRes
import com.babatts.overlay.R
import org.json.JSONException
import org.json.JSONObject

/** One third-party component shipped in the app, as listed in `res/raw/credits.json`. */
data class Credit(
    val name: String,
    val copyright: String,
    val licence: String,
    val url: String,
    val modules: List<String>,
    val notice: String,
    /** Key of a bundled raw notice file shown below [notice], see [Credits.noticeRes]. */
    val noticeFile: String? = null
)

/** A licence the app credits under: either its full text is bundled, or its terms are linked. */
data class Licence(
    val key: String,
    val title: String,
    @param:RawRes val textRes: Int?,
    val termsUrl: String?
)

object Credits {

    /** Display order of the licences screen. */
    val LICENCES: List<Licence> = listOf(
        Licence("apache_2_0", "Apache License 2.0", R.raw.licence_apache_2_0, null),
        Licence("bsd_3_clause_rnnoise", "BSD 3-Clause License", R.raw.licence_bsd_3_clause_rnnoise, null),
        Licence("mit_slf4j", "MIT License", R.raw.licence_mit_slf4j, null),
        Licence("bouncy_castle", "Bouncy Castle Licence", R.raw.licence_bouncy_castle, null),
        Licence("ofl_1_1", "SIL Open Font License 1.1", R.raw.licence_ofl_1_1, null),
        Licence("mpl_2_0", "Mozilla Public License 2.0", null, "https://mozilla.org/MPL/2.0/"),
        Licence(
            "play_core_sdk_terms",
            "Play Core Software Development Kit Terms of Service",
            null,
            "https://developer.android.com/guide/playcore/license"
        ),
        Licence(
            "android_sdk_license",
            "Android Software Development Kit License",
            null,
            "https://developer.android.com/studio/terms"
        )
    )

    fun licence(key: String): Licence? = LICENCES.firstOrNull { it.key == key }

    /** Bundled notice files a credit can point at with `noticeFile`. */
    private val NOTICE_FILES: Map<String, Int> = mapOf(
        "google_sdk_third_party" to R.raw.notice_google_sdk_third_party
    )

    @RawRes
    fun noticeRes(key: String): Int? = NOTICE_FILES[key]

    /** Parses `credits.json`; throws [IllegalArgumentException] if an entry lacks a required field. */
    fun parse(json: String): List<Credit> {
        try {
            val array = JSONObject(json).getJSONArray("credits")
            return (0 until array.length()).map { i ->
                val item = array.getJSONObject(i)
                val modules = item.optJSONArray("modules")
                Credit(
                    name = item.getString("name"),
                    copyright = item.getString("copyright"),
                    licence = item.getString("licence"),
                    url = item.getString("url"),
                    modules = if (modules == null) emptyList() else (0 until modules.length()).map { modules.getString(it) },
                    notice = item.optString("notice", ""),
                    noticeFile = if (item.has("noticeFile")) item.getString("noticeFile") else null
                )
            }
        } catch (e: JSONException) {
            throw IllegalArgumentException("Malformed credits.json: ${e.message}", e)
        }
    }

    /** Credits grouped by licence, in [LICENCES] order, names sorted case-insensitively within each group. */
    fun grouped(credits: List<Credit>): List<Pair<Licence, List<Credit>>> =
        LICENCES.mapNotNull { licence ->
            val group = credits.filter { it.licence == licence.key }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            if (group.isEmpty()) null else licence to group
        }
}
