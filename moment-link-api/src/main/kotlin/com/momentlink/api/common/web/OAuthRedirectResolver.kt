package com.momentlink.api.common.web

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.web.util.UriComponentsBuilder
import java.net.URI

@Component
class OAuthRedirectResolver(@Value("\${oauth.local-proxy-origin:}") localProxyOrigin: String) {
    private val localOrigin = localProxyOrigin.takeIf { it.isNotBlank() }?.let(URI::create)

    // Vite는 Google에서 localhost로 돌아오는 콜백에도 같은 Origin을 붙인다.
    fun forOrigin(origin: String?): OAuthRedirectTarget =
        OAuthRedirectTarget(localOrigin?.takeIf { it.toString() == origin })
}

class OAuthRedirectTarget internal constructor(private val localOrigin: URI?) {
    fun resolve(configuredUrl: String): String {
        if (localOrigin == null) return configuredUrl

        return UriComponentsBuilder.fromUriString(configuredUrl)
            .scheme(localOrigin.scheme)
            .host(localOrigin.host)
            .port(localOrigin.port)
            .build(true)
            .toUriString()
    }
}
