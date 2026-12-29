package dev.skydroid

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import javax.net.ssl.SSLHandshakeException

/** Offline contract checks. All keys and claims are test fixtures. */
class SignInTest {
    private val client = "oaiapp_fixture"
    private val nonce = "fixture-random"
    private val now = System.currentTimeMillis() / 1000

    private fun b64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun data(value: JSONObject) = b64(value.toString().toByteArray())
    private fun claims() = JSONObject().put("iss", OpenAiHttp.ISSUER).put("sub", "user")
        .put("aud", client).put("nonce", nonce).put("exp", now + 600)
    private val keys get() = (pair.public as RSAPublicKey).let {
        val key = JSONObject().put("kty", "RSA").put("kid", "unit").put("use", "sig")
            .put("n", b64(it.modulus.toByteArray())).put("e", b64(it.publicExponent.toByteArray()))
        JSONObject().put("keys", JSONArray().put(key))
    }
    private fun token(body: JSONObject = claims()): String {
        val prefix = data(JSONObject().put("kid", "unit").put("alg", "RS256")) + "." + data(body)
        val signature = Signature.getInstance("SHA256withRSA").apply {
            initSign(pair.private)
            update(prefix.toByteArray())
        }
        return prefix + "." + b64(signature.sign())
    }
    private fun expectError(label: String, jwt: String) {
        val failure = assertThrows(OpenAiHttp.Failure::class.java) {
            BrowserLogin.verify(jwt, client, nonce, keys)
        }
        assertTrue(failure.message, failure.message!!.contains(label))
        assertFalse(failure.message!!.contains(nonce))
        assertFalse(failure.message!!.contains(jwt))
    }

    @Test fun supportsSingleAndAuthorizedMultipleAudiences() {
        val body = claims().put("aud", JSONArray().put("other").put(client)).put("azp", client)
        for (jwt in listOf(token(), token(body))) {
            assertEquals("user", BrowserLogin.verify(jwt, client, nonce, keys).getString("sub"))
        }
    }

    @Test fun rejectsWrongOrMissingClaimsEvenWhenSigned() {
        for ((claim, value, label) in listOf(
            Triple("nonce", "stale", "NONCE"), Triple("iss", "https://example.invalid", "ISSUER"),
            Triple("aud", "unrelated", "AUDIENCE"), Triple("azp", "unrelated", "AUDIENCE"),
            Triple("sub", "", "SUBJECT"), Triple("exp", now - 5, "TIME")
        )) expectError(label, token(claims().put(claim, value)))
        expectError("NONCE", token(claims().apply { remove("nonce") }))
        expectError("AUDIENCE", token(claims().put("aud", JSONArray().put("other").put(client))))
    }

    @Test fun rejectsUnverifiedIdentityAndMalformedResponses() {
        val jwt = token()
        val other = token(claims().put("sub", "different"))
        expectError("SIGNATURE", jwt.substringBeforeLast('.') + "." + other.substringAfterLast('.'))
        expectError("FORMAT", "not-an-id-token")
        expectError("FORMAT", "xxx.yyy.zzz")
    }

    @Test fun connectionMessagesNeverIncludeSensitiveDetails() {
        val privateText = "private-response-or-authorization-code"
        for ((error, label) in listOf(
            UnknownHostException(privateText) to "DNS",
            SocketTimeoutException(privateText) to "TIMEOUT",
            SSLHandshakeException(privateText) to "TLS",
            IOException(privateText) to "NETWORK",
            JSONException(privateText) to "FORMAT",
            OpenAiHttp.Failure(privateText, 400) to "400",
            OpenAiHttp.Failure(privateText, 429) to "429",
            OpenAiHttp.Failure(privateText, 503) to "503"
        )) for (step in listOf("EXCHANGE", "KEYS")) {
            val shown = BrowserLogin.requestFailure(step, error).message!!
            assertTrue(shown, shown.contains("$step-$label"))
            assertFalse(shown.contains(privateText))
        }
    }

    @Test fun browserPageNeverAuthenticatesOrForwardsCredentials() {
        for (ok in listOf(true, false)) {
            val response = String(BrowserLogin.returnPage(ok, true), Charsets.UTF_8)
            val html = response.substringAfter("\r\n\r\n")
            assertTrue(response.contains("Content-Length: " + html.toByteArray().size + "\r\n"))
            assertTrue(response.contains("Cache-Control: no-store"))
            assertTrue(response.contains("Referrer-Policy: no-referrer"))
            assertTrue(html.contains("history.replaceState"))
            assertTrue(html.contains("intent://signin/return#Intent;scheme=skydroid-auth;package=dev.skydroid;end"))
            assertFalse(html.contains('?'))
            assertFalse(html.contains("connected", ignoreCase = true))
            assertEquals(ok, html.contains("Finish in SkyDroid"))
            val auto = String(BrowserLogin.returnToSkyDroid(ok, true), Charsets.UTF_8)
            assertTrue(auto.startsWith("HTTP/1.1 303"))
            assertTrue(auto.contains("Location: skydroid-auth://signin/return\r\n"))
            assertTrue(auto.contains("Cache-Control: no-store"))
            assertTrue(auto.contains("Referrer-Policy: no-referrer"))
            assertFalse(auto.contains('?'))
            assertTrue(auto.substringAfter("\r\n\r\n").isEmpty())
            assertTrue(String(BrowserLogin.returnToSkyDroid(ok, false)).contains("Return to SkyDroid"))
        }
        assertFalse(String(BrowserLogin.returnPage(true, false)).contains("intent://"))
    }

    companion object {
        private val pair by lazy { KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair() }
    }
}
