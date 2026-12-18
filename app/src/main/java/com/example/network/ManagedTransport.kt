package com.example.network

import com.example.data.model.ForwardConfig
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/** Keep the selected Central HTTP origin separate from foreign transport and authority. */
object ManagedTransport {
    const val CENTRAL_HOST = "87.107.160.251"

    fun canonical(url: HttpUrl): HttpUrl =
        if (url.host == CENTRAL_HOST && url.scheme == "https" && url.port == 443)
            url.newBuilder().scheme("http").port(80).build()
        else url

    fun isSelectedHttp(url: HttpUrl): Boolean =
        url.scheme == "http" && url.host == CENTRAL_HOST && url.port == 80

    fun permitsForwarderTransport(url: HttpUrl): Boolean =
        if (url.host == CENTRAL_HOST) isSelectedHttp(url) else url.isHttps

    fun endpoint(value: String): String = value.toHttpUrlOrNull()?.let { canonical(it).toString() } ?: value

    fun configuration(config: ForwardConfig): ForwardConfig {
        val effective = endpoint(config.endpointUrl)
        val central = effective.toHttpUrlOrNull()?.host == CENTRAL_HOST
        return config.copy(endpointUrl = effective,
            configManifestUrl = channel(config.configManifestUrl.ifBlank { com.example.BuildConfig.DEFAULT_CONFIG_URL }, central),
            updateManifestUrl = channel(config.updateManifestUrl.ifBlank { com.example.BuildConfig.DEFAULT_UPDATE_URL }, central))
    }

    /** Old hosted channels must not make a Central HTTP profile contact another origin. */
    private fun channel(value: String, central: Boolean): String {
        if (!central) return value
        return value.toHttpUrlOrNull()?.let(::canonical)
            ?.takeIf { isSelectedHttp(it) && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null }
            ?.toString().orEmpty()
    }

    internal fun assetClient(client: OkHttpClient, url: HttpUrl): OkHttpClient =
        if (isSelectedHttp(url)) client.newBuilder().followRedirects(false).followSslRedirects(false).build() else client

    fun initialConfiguration(): ForwardConfig = configuration(ForwardConfig(
        endpointUrl = com.example.BuildConfig.DEFAULT_ENDPOINT_URL.ifBlank { ForwardConfig().endpointUrl }))
}
