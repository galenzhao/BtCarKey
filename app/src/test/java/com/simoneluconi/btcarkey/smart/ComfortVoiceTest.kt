package com.simoneluconi.btcarkey.smart

import org.junit.Assert.assertEquals
import org.junit.Test

class ComfortVoiceTest {

    @Test
    fun `the furthest-up slider wins, even when none is very high`() {
        val levels = listOf(
            StreamLevel(VoiceRoute.MEDIA, volume = 3, max = 15),
            StreamLevel(VoiceRoute.ALARM, volume = 3, max = 7),
            StreamLevel(VoiceRoute.RING, volume = 4, max = 15),
            StreamLevel(VoiceRoute.NOTIFICATION, volume = 2, max = 15),
        )
        assertEquals(VoiceRoute.ALARM, loudestRoute(levels, ringerAudible = true))
    }

    @Test
    fun `a quiet ringer is not chosen while the phone is on vibrate`() {
        val levels = listOf(
            StreamLevel(VoiceRoute.MEDIA, volume = 2, max = 15),
            StreamLevel(VoiceRoute.ALARM, volume = 1, max = 7),
            StreamLevel(VoiceRoute.RING, volume = 15, max = 15),
            StreamLevel(VoiceRoute.NOTIFICATION, volume = 15, max = 15),
        )
        assertEquals(VoiceRoute.ALARM, loudestRoute(levels, ringerAudible = false))
        assertEquals(VoiceRoute.RING, loudestRoute(levels, ringerAudible = true))
    }

    @Test
    fun `a tie prefers the alarm, and zero everywhere still tries the alarm`() {
        val tied = listOf(
            StreamLevel(VoiceRoute.MEDIA, volume = 5, max = 10),
            StreamLevel(VoiceRoute.ALARM, volume = 5, max = 10),
        )
        assertEquals(VoiceRoute.ALARM, loudestRoute(tied, ringerAudible = true))
        val silent = listOf(
            StreamLevel(VoiceRoute.MEDIA, volume = 0, max = 15),
            StreamLevel(VoiceRoute.ALARM, volume = 0, max = 7),
            StreamLevel(VoiceRoute.RING, volume = 0, max = 15),
        )
        assertEquals(VoiceRoute.ALARM, loudestRoute(silent, ringerAudible = true))
    }

    @Test
    fun `the assistant counts, including while the phone is on vibrate`() {
        val levels = listOf(
            StreamLevel(VoiceRoute.MEDIA, volume = 4, max = 15),
            StreamLevel(VoiceRoute.ALARM, volume = 2, max = 7),
            StreamLevel(VoiceRoute.RING, volume = 6, max = 15),
            StreamLevel(VoiceRoute.NOTIFICATION, volume = 5, max = 15),
            StreamLevel(VoiceRoute.ASSISTANT, volume = 4, max = 5),
        )
        assertEquals(VoiceRoute.ASSISTANT, loudestRoute(levels, ringerAudible = false))
        assertEquals(VoiceRoute.ASSISTANT, loudestRoute(levels, ringerAudible = true))
    }
}
