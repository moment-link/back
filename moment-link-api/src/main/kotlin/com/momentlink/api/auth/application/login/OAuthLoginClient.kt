package com.momentlink.api.auth.application.login

import com.momentlink.api.auth.application.dto.OAuthUserProfile
import com.momentlink.api.common.web.OAuthRedirectTarget
import com.momentlink.domain.user.LoginProvider

interface OAuthLoginClient {

    val provider: LoginProvider

    fun createAuthorizationUrl(state: String, target: OAuthRedirectTarget): String

    fun getUserProfile(code: String, target: OAuthRedirectTarget): OAuthUserProfile
}
