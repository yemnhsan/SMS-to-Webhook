package com.payment.smsforwarder.data.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionStateStoreTest {

    @Test
    fun extractsCleanHostFromHttpsUrl() {
        assertEquals(
            "yeomunhasan.dev",
            ConnectionStateStore.extractHost("https://yeomunhasan.dev/api/inbox/submissions")
        )
    }

    @Test
    fun keepsNonDefaultPortInHost() {
        assertEquals(
            "10.0.2.2:8787",
            ConnectionStateStore.extractHost("http://10.0.2.2:8787/webhook/payments")
        )
    }

    @Test
    fun omitsDefaultHttpsPort() {
        assertEquals(
            "api.example.com",
            ConnectionStateStore.extractHost("https://api.example.com:443/webhook")
        )
    }

    @Test
    fun handlesEmptyUrlSafely() {
        assertEquals("", ConnectionStateStore.extractHost("   "))
    }
}
