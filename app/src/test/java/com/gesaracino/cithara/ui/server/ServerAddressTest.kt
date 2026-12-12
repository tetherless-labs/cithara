package com.gesaracino.cithara.ui.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerAddressTest {
    @Test
    fun anHttpOrHttpsAddressThatOkHttpParsesIsValid() {
        assertTrue(ServerAddress.isValid("http://10.0.2.2:4533"))
        assertTrue(ServerAddress.isValid("https://music.example.com"))
        assertTrue(ServerAddress.isValid("https://music.example.com/navidrome"))
        assertTrue(ServerAddress.isValid("http://[::1]:4533"))
    }

    @Test
    fun theSchemeIsValidInAnyCase() {
        // What URLUtil.isValidUrl allowed, and what a keyboard that capitalises gives.
        assertTrue(ServerAddress.isValid("Http://192.168.1.20:4533"))
        assertTrue(ServerAddress.isValid("HTTPS://music.example.com"))
    }

    @Test
    fun anythingElseIsNotValid() {
        assertFalse(ServerAddress.isValid(""))
        assertFalse(ServerAddress.isValid("music.example.com"))
        assertFalse(ServerAddress.isValid("ftp://music.example.com"))
        assertFalse(ServerAddress.isValid("file:///sdcard/music"))
        assertFalse(ServerAddress.isValid("http://"))
        assertFalse(ServerAddress.isValid("http://navi.example com"))
        assertFalse(ServerAddress.isValid("https:// "))
    }

    @Test
    fun theSurroundingSpacesAreNotPartOfTheAddress() {
        assertTrue(ServerAddress.isValid(" https://music.example.com "))
        assertEquals("https://music.example.com", ServerAddress.normalize(" https://music.example.com "))
    }

    @Test
    fun normalizingLowersOnlyTheScheme() {
        assertEquals("http://192.168.1.20:4533", ServerAddress.normalize("Http://192.168.1.20:4533"))
        assertEquals("https://Music.Example.com/NaviDrome", ServerAddress.normalize("HTTPS://Music.Example.com/NaviDrome"))
    }

    @Test
    fun anAddressThatIsAlreadyNormalIsLeftAlone() {
        assertEquals("https://music.example.com/", ServerAddress.normalize("https://music.example.com/"))
        assertEquals("http://10.0.2.2:4533", ServerAddress.normalize("http://10.0.2.2:4533"))
        // Not an address yet: it is only trimmed, never invented.
        assertEquals("music.example.com", ServerAddress.normalize("music.example.com"))
        assertEquals("", ServerAddress.normalize(""))
    }

    @Test
    fun savedAsIsShownOnlyWhenTheSavedStringDiffersFromTheTypedOne() {
        assertEquals("http://192.168.1.20:4533", ServerAddress.savedAs("Http://192.168.1.20:4533"))
        assertEquals("https://music.example.com", ServerAddress.savedAs("https://music.example.com "))
        assertNull(ServerAddress.savedAs("https://music.example.com"))
        assertNull(ServerAddress.savedAs("http://10.0.2.2:4533/"))
    }

    @Test
    fun savedAsIsNotShownForSomethingThatIsNotAnAddress() {
        assertNull(ServerAddress.savedAs(""))
        assertNull(ServerAddress.savedAs("Htt"))
        assertNull(ServerAddress.savedAs("Http://"))
        assertNull(ServerAddress.savedAs("Music.example.com"))
    }

    @Test
    fun theDefaultNameIsTheHostWithThePortWhenThereIsOne() {
        assertEquals("music.example.com", ServerAddress.defaultName("https://music.example.com"))
        assertEquals("music.example.com", ServerAddress.defaultName("https://music.example.com/navidrome/"))
        assertEquals("10.0.2.2:4533", ServerAddress.defaultName("Http://10.0.2.2:4533"))
        assertEquals("host", ServerAddress.defaultName("https://user:secret@host/path"))
    }

    @Test
    fun privateAndLinkLocalIpv4AddressesAreOnTheLocalNetwork() {
        assertTrue(ServerAddress.isLocalNetwork("http://10.0.2.2:4533"))
        assertTrue(ServerAddress.isLocalNetwork("http://10.255.255.255"))
        assertTrue(ServerAddress.isLocalNetwork("http://172.16.0.1"))
        assertTrue(ServerAddress.isLocalNetwork("http://172.31.255.254:4533/navidrome"))
        assertTrue(ServerAddress.isLocalNetwork("https://192.168.1.10:4533"))
        assertTrue(ServerAddress.isLocalNetwork("http://169.254.10.20"))
        assertTrue(ServerAddress.isLocalNetwork(" Http://192.168.0.5:4533 "))
    }

    @Test
    fun ipv4AddressesAroundThePrivateRangesAreNot() {
        assertFalse(ServerAddress.isLocalNetwork("http://172.15.255.255"))
        assertFalse(ServerAddress.isLocalNetwork("http://172.32.0.1"))
        assertFalse(ServerAddress.isLocalNetwork("http://192.167.1.1"))
        assertFalse(ServerAddress.isLocalNetwork("http://192.169.1.1"))
        assertFalse(ServerAddress.isLocalNetwork("http://11.0.0.1"))
        assertFalse(ServerAddress.isLocalNetwork("http://169.253.1.1"))
        assertFalse(ServerAddress.isLocalNetwork("http://8.8.8.8:4533"))
        assertFalse(ServerAddress.isLocalNetwork("https://203.0.113.7"))
    }

    @Test
    fun uniqueLocalAndLinkLocalIpv6AddressesAreOnTheLocalNetwork() {
        assertTrue(ServerAddress.isLocalNetwork("http://[fd00::1]:4533"))
        assertTrue(ServerAddress.isLocalNetwork("http://[fc00::1]"))
        assertTrue(ServerAddress.isLocalNetwork("http://[fdab:cd12:3456::10]/music"))
        assertTrue(ServerAddress.isLocalNetwork("http://[fe80::1234:5678]:4533"))
        assertTrue(ServerAddress.isLocalNetwork("http://[febf::1]"))
    }

    @Test
    fun otherIpv6AddressesAreNot() {
        assertFalse(ServerAddress.isLocalNetwork("http://[::1]:4533"))
        assertFalse(ServerAddress.isLocalNetwork("http://[::]"))
        assertFalse(ServerAddress.isLocalNetwork("http://[fec0::1]"))
        assertFalse(ServerAddress.isLocalNetwork("http://[fbff::1]"))
        assertFalse(ServerAddress.isLocalNetwork("http://[2001:db8::1]"))
        assertFalse(ServerAddress.isLocalNetwork("http://[2606:4700::1111]:4533"))
    }

    @Test
    fun dotLocalNamesAndSingleLabelNamesAreOnTheLocalNetwork() {
        assertTrue(ServerAddress.isLocalNetwork("http://navidrome.local:4533"))
        assertTrue(ServerAddress.isLocalNetwork("http://MyNas.LOCAL"))
        assertTrue(ServerAddress.isLocalNetwork("http://nas"))
        assertTrue(ServerAddress.isLocalNetwork("http://nas:4533/rest"))
    }

    @Test
    fun loopbackIsNotTheLocalNetwork() {
        assertFalse(ServerAddress.isLocalNetwork("http://127.0.0.1:4533"))
        assertFalse(ServerAddress.isLocalNetwork("http://127.1.2.3"))
        assertFalse(ServerAddress.isLocalNetwork("http://localhost:4533"))
        assertFalse(ServerAddress.isLocalNetwork("http://LOCALHOST"))
    }

    @Test
    fun carrierGradeNatPublicAddressesAndNormalDomainNamesAreNot() {
        assertFalse(ServerAddress.isLocalNetwork("http://100.64.0.1"))
        assertFalse(ServerAddress.isLocalNetwork("http://100.127.255.255"))
        assertFalse(ServerAddress.isLocalNetwork("https://music.example.com"))
        assertFalse(ServerAddress.isLocalNetwork("https://music.example.com:4533/navidrome"))
        assertFalse(ServerAddress.isLocalNetwork("https://locale.example.com"))
        assertFalse(ServerAddress.isLocalNetwork("https://example.local.example.com"))
    }

    @Test
    fun whatIsNotAnAddressIsNotOnTheLocalNetwork() {
        assertFalse(ServerAddress.isLocalNetwork(""))
        assertFalse(ServerAddress.isLocalNetwork("192.168.1.10"))
        assertFalse(ServerAddress.isLocalNetwork("ftp://192.168.1.10"))
        assertFalse(ServerAddress.isLocalNetwork("http://"))
        assertFalse(ServerAddress.isLocalNetwork("http://192.168.1.10 :4533"))
    }
}
