package com.aurora.cinema

import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.util.Locale

/**
 * Anti-Popup & Ad-Redirect Shield for Aurora.
 *
 * - Keeps top-level navigation strictly pinned to the Aurora origin so third-party video
 *   embeds can never hijack the main frame or open random ad pages in Chrome.
 * - Allows legitimate video embed iframes and player CDNs to load cleanly.
 * - Silently blocks known streaming popunder/redirect ad networks and non-HTTP schemes
 *   inside embedded frames.
 */
object AdBlockFilter {

    private val ALLOWED_SCHEMES = setOf("https", "http")

    /**
     * Known streaming embed providers and essential web assets that must never be blocked.
     */
    private val ALLOWED_EMBED_HOSTS = setOf(
        "vidlink.pro",
        "vidsrc.to",
        "vidsrc.xyz",
        "vidsrc.me",
        "vidsrc.cc",
        "vidsrc.net",
        "vidsrc.icu",
        "vidsrc.in",
        "vidsrc.pm",
        "vidsrc.dev",
        "vidsrc.rip",
        "embed.su",
        "multiembed.mov",
        "2embed.cc",
        "2embed.org",
        "autoembed.cc",
        "superembed.stream",
        "moviesapi.club",
        "smashy.stream",
        "nontongo.win",
        "videasy.net",
        "vidbinge.com",
        "vidplay.online",
        "megacloud.tv",
        "rabbitstream.net",
        "dokicloud.one",
        "cloudnestra.com",
        "tmdb.org",
        "themoviedb.org",
        "fonts.googleapis.com",
        "fonts.gstatic.com",
        "cdnjs.cloudflare.com",
        "cdn.jsdelivr.net",
        "unpkg.com",
        "youtube.com",
        "youtube-nocookie.com",
        "youtu.be",
        "googlevideo.com",
        "ytimg.com"
    )

    /**
     * Common popunder, redirect, and malvertising domains frequently bundled inside
     * third-party streaming iframes.
     */
    private val BLOCKED_AD_HOSTS = setOf(
        "popads.net",
        "popcash.net",
        "propellerads.com",
        "propellerclick.com",
        "adsterra.com",
        "adsterratools.com",
        "highperformanceformat.com",
        "highcpmrevenuegate.com",
        "profitablegatecpm.com",
        "profitabledisplaynetwork.com",
        "effectivegatecpm.com",
        "topcreativeformat.com",
        "exoclick.com",
        "exosrv.com",
        "juicyads.com",
        "trafficjunky.net",
        "trafficjunky.com",
        "clickadu.com",
        "clickadilla.com",
        "hilltopads.net",
        "monetag.com",
        "onclickalgo.com",
        "onclickmax.com",
        "onclickperformance.com",
        "onclkds.com",
        "pushame.com",
        "pushwhy.com",
        "acscdn.com",
        "alwingulla.com",
        "dolohen.com",
        "glizauvo.net",
        "woapsoor.com",
        "whos.amung.us",
        "histats.com",
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adnxs.com",
        "taboola.com",
        "outbrain.com",
        "mgid.com",
        "revcontent.com",
        "admaven.com",
        "ad-maven.com",
        "adskeeper.com",
        "adcash.com",
        "galaksion.com",
        "richpush.co",
        "evadav.com",
        "tsyndicate.com",
        "realsrv.com",
        "syndication.realsrv.com",
        "mc.yandex.ru",
        "bet365.com",
        "1xbet.com",
        "chaturbate.com",
        "stripchat.com",
        "bongacams.com",
        "livejasmin.com"
    )

    /**
     * Returns true if [uri] belongs to the Aurora host and is allowed for top-level navigation.
     */
    fun isAuroraUrl(uri: Uri?): Boolean {
        if (uri == null) return false
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
        val host = uri.host?.lowercase(Locale.US) ?: return false
        return scheme in ALLOWED_SCHEMES && host == AuroraConfig.HOST.lowercase(Locale.US)
    }

    /**
     * Returns true if an iframe/subframe navigation to [uri] should be allowed.
     * Blocks custom app-hijack schemes (intent://, market://, etc.) and known ad networks,
     * while allowing video embeds and their inner player frames to function smoothly.
     */
    fun isAllowedSubframeUrl(uri: Uri?): Boolean {
        if (uri == null) return false
        val raw = uri.toString()
        if (raw == "about:blank" || raw.startsWith("blob:")) return true

        val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
        if (scheme !in ALLOWED_SCHEMES) return false

        val host = uri.host?.lowercase(Locale.US) ?: return false
        if (host == AuroraConfig.HOST.lowercase(Locale.US)) return true
        if (matchesDomainSet(host, ALLOWED_EMBED_HOSTS)) return true
        if (matchesDomainSet(host, BLOCKED_AD_HOSTS)) return false
        return true
    }

    /**
     * Returns true if a subresource request (script, XHR, iframe) should be silently blocked.
     */
    fun shouldBlockSubresource(uri: Uri?): Boolean {
        val host = uri?.host?.lowercase(Locale.US) ?: return false
        if (host == AuroraConfig.HOST.lowercase(Locale.US)) return false
        if (matchesDomainSet(host, ALLOWED_EMBED_HOSTS)) return false
        return matchesDomainSet(host, BLOCKED_AD_HOSTS)
    }

    /**
     * Empty response returned to WebView when an ad/popunder subresource is intercepted.
     */
    fun emptyBlockedResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    private fun matchesDomainSet(host: String, domains: Set<String>): Boolean {
        if (host in domains) return true
        for (domain in domains) {
            if (host.endsWith(".$domain")) return true
        }
        return false
    }
}
