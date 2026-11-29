package com.example.comicontrol

/**
 * Sample configuration class whose string literals are encrypted at build time by StringFog.
 */


object SecretConfig {
    val apiBaseUrl: String = "https://api.example.com/v1/"
    val apiKey: String = "demo-secret-api-key-98765"

    fun buildAuthHeader(token: String): String = "Bearer " + token
}
