package com.momentlink.api.auth

import com.momentlink.api.auth.application.AuthService
import com.momentlink.api.auth.application.dto.LoginResResult
import com.momentlink.api.auth.application.login.GoogleOAuthLoginClient
import com.momentlink.api.auth.application.provider.GoogleOAuthProperties
import com.momentlink.api.auth.common.BusinessException
import com.momentlink.api.auth.common.web.AuthProperties
import com.momentlink.api.auth.port.`in`.AuthController
import com.momentlink.api.auth.port.out.OAuthLoginStateStore
import com.momentlink.api.common.web.ErrorCode
import com.momentlink.api.common.web.OAuthRedirectResolver
import com.momentlink.api.common.web.OAuthRedirectTarget
import com.momentlink.api.common.web.TokenCookieProvider
import com.momentlink.api.storage.application.StorageProperties
import com.momentlink.api.storage.application.StorageService
import com.momentlink.api.storage.infra.google.GoogleDriveOAuthClient
import com.momentlink.api.storage.port.`in`.StorageCallbackController
import com.momentlink.domain.storage.StorageConnectState
import com.momentlink.domain.storage.StorageProvider
import com.momentlink.domain.user.LoginProvider
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.mock.http.client.MockClientHttpResponse
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.client.RestClient
import java.net.URI
import java.net.URLDecoder
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class OAuthRedirectTest {
    private val local = "https://localhost:5173"
    private val frontend = "https://momentlink.org"
    private val api = "https://api.momentlink.org"
    private val frontends = listOf(null to frontend, local to local)
    private val resolver = OAuthRedirectResolver(local)
    private val loginReturnPath = "/oauth/callback?next=%2Fhost"
    private val driveReturnPath = "/host/events?next=%2Fhost"
    private val loginPath = "/api/v1/auth/callback/google"
    private val drivePath = "/api/v1/storage/callback/google-drive"
    private val google = GoogleOAuthProperties(
        clientId = "client", clientSecret = "secret",
        authorizationUri = "https://google.example/authorize", tokenUri = "https://google.example/token",
        userInfoUri = "https://google.example/userinfo", redirectUri = api + loginPath,
    )
    private val storage = StorageProperties(
        frontendRedirectUrl = frontend + driveReturnPath, tokenEncryptionKey = "unused",
        googleDrive = StorageProperties.GoogleDrive(
            clientId = google.clientId, clientSecret = google.clientSecret,
            authorizationUri = google.authorizationUri, tokenUri = google.tokenUri,
            revokeUri = "https://google.example/revoke", userInfoUri = google.userInfoUri,
            redirectUri = api + drivePath, folderPrefix = "unused",
        ),
    )

    @Test
    fun `only the configured local proxy origin changes the destination`() {
        val path = "/oauth/callback?next=%2Fhost"
        val url = frontend + path
        for (origin in listOf(null, frontend, "https://another.example", "$local/", "http://localhost:5173")) {
            assertEquals(url, resolver.forOrigin(origin).resolve(url))
        }
        assertEquals(local + path, resolver.forOrigin(local).resolve(url))
        assertEquals(url, OAuthRedirectResolver("").forOrigin(local).resolve(url))
    }

    @Test
    fun `Google login and Drive send the same redirect URI in authorization and token exchange`() {
        for ((origin, expectedBase) in listOf(null to api, local to local)) {
            val exchanges = mutableListOf<String>()
            val builder = RestClient.builder().requestInterceptor { request, body, _ ->
                val json = when (request.uri.toString()) {
                    google.tokenUri -> {
                        exchanges += redirectUri(body.decodeToString())
                        """{"access_token":"access","refresh_token":"refresh","scope":"https://www.googleapis.com/auth/drive.file"}"""
                    }
                    google.userInfoUri -> """{"sub":"subject","email":"host@example.org","email_verified":true}"""
                    else -> error("Unexpected request to ${request.uri}")
                }
                MockClientHttpResponse(json.toByteArray(), HttpStatus.OK).apply {
                    headers.contentType = MediaType.APPLICATION_JSON
                }
            }
            val login = GoogleOAuthLoginClient(google, builder)
            val drive = GoogleDriveOAuthClient(storage, builder)
            val target = resolver.forOrigin(origin)

            val loginUrl = login.createAuthorizationUrl("login-state", target)
            val driveUrl = drive.createAuthorizationUrl("drive-state", target)
            login.getUserProfile("login-code", target)
            drive.exchangeCode("drive-code", target)

            val authorized = listOf(loginUrl, driveUrl).map { redirectUri(URI.create(it).rawQuery) }
            assertEquals(listOf(expectedBase + loginPath, expectedBase + drivePath), authorized)
            assertEquals(authorized, exchanges)
        }
    }

    private fun redirectUri(parameters: String): String {
        val encoded = parameters.split('&').single { it.startsWith("redirect_uri=") }.substringAfter('=')
        return URLDecoder.decode(encoded, Charsets.UTF_8)
    }

    private fun authController(service: AuthService, states: OAuthLoginStateStore) =
        AuthController(service, states, TokenCookieProvider(), AuthProperties(frontend + loginReturnPath), resolver)

    private fun <T : Any> eq(value: T): T = ArgumentMatchers.eq(value) ?: value
    private fun anyTarget(): OAuthRedirectTarget = ArgumentMatchers.any() ?: resolver.forOrigin(null)

    @Test
    fun `login returns successful and denied attempts to the originating frontend`() {
        val service = mock(AuthService::class.java)
        `when`(service.getUserAndLogin(eq(LoginProvider.GOOGLE), eq("code"), anyTarget()))
            .thenReturn(LoginResResult("refresh", Instant.now().plusSeconds(3600)))
        val controller = authController(service, mock(OAuthLoginStateStore::class.java))
        for ((origin, expectedBase) in frontends) {
            val success = controller.callback("google", "code", "state", null, "state", origin, MockHttpServletResponse())
            val denial = controller.callback(
                "google", null, "state", "access_denied", "state", origin, MockHttpServletResponse(),
            )
            val page = expectedBase + loginReturnPath
            assertEquals(page, success.headers.location.toString())
            assertEquals("$page&error=${ErrorCode.OAUTH_LOGIN_FAILED.code}", denial.headers.location.toString())
        }
    }

    @Test
    fun `Drive connection returns the event and result to the originating frontend`() {
        val state = StorageConnectState("state", 1, 7, StorageProvider.GOOGLE_DRIVE, Instant.MAX)
        val service = mock(StorageService::class.java)
        `when`(service.consumeState("google-drive", "state", "state")).thenReturn(state)
        doThrow(BusinessException(ErrorCode.STORAGE_CONNECT_FAILED)).`when`(service)
            .completeConnection(eq(state), ArgumentMatchers.isNull(), eq("access_denied"), anyTarget())
        val controller = StorageCallbackController(service, storage, resolver)

        for ((origin, expectedBase) in frontends) {
            val success = controller.callback(
                "google-drive", "code", "state", null, "state", origin, MockHttpServletResponse(),
            )
            val denial = controller.callback(
                "google-drive", null, "state", "access_denied", "state", origin, MockHttpServletResponse(),
            )
            val page = expectedBase + driveReturnPath + "&eventId=7"
            assertEquals("$page&result=connected", success.headers.location.toString())
            assertEquals(
                "$page&result=failed&error=${ErrorCode.STORAGE_CONNECT_FAILED.code}", denial.headers.location.toString(),
            )
        }
    }

    @Test
    fun `invalid states stop both callbacks before exchanging a code`() {
        val auth = mock(AuthService::class.java)
        val states = mock(OAuthLoginStateStore::class.java)
        doThrow(BusinessException(ErrorCode.INVALID_OAUTH_STATE)).`when`(states)
            .validateAndConsume("GOOGLE", "state", "other")
        val login = authController(auth, states)
        val driveService = mock(StorageService::class.java)
        `when`(driveService.consumeState("google-drive", "state", "other"))
            .thenThrow(BusinessException(ErrorCode.INVALID_STORAGE_STATE))
        val drive = StorageCallbackController(driveService, storage, resolver)

        for ((origin, expectedBase) in frontends) {
            val result = login.callback("google", "code", "state", null, "other", origin, MockHttpServletResponse())
            val failurePage = expectedBase + loginReturnPath + "&error=" + ErrorCode.INVALID_OAUTH_STATE.code
            assertEquals(failurePage, result.headers.location.toString())
            val failure = assertFailsWith<BusinessException> {
                drive.callback("google-drive", "code", "state", null, "other", origin, MockHttpServletResponse())
            }
            assertEquals(ErrorCode.INVALID_STORAGE_STATE, failure.errorCode)
        }
        verifyNoInteractions(auth)
        verify(driveService, times(frontends.size)).consumeState("google-drive", "state", "other")
        verifyNoMoreInteractions(driveService)
    }
}
