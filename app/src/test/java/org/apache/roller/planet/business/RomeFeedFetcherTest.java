/*
 * Copyright 2005 Sun Microsystems, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.roller.planet.business;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.apache.roller.planet.business.fetcher.FeedFetcher;
import org.apache.roller.planet.business.fetcher.FetcherException;
import org.apache.roller.planet.business.fetcher.RomeFeedFetcher;
import org.apache.roller.planet.pojos.Subscription;
import org.apache.roller.weblogger.TestUtils;
import org.apache.roller.weblogger.business.WebloggerFactory;
import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.apache.hc.client5.http.DnsResolver;


/**
 * Test database implementation of PlanetManager.
 */
public class RomeFeedFetcherTest  {
    
    public static Log log = LogFactory.getLog(RomeFeedFetcherTest.class);
    
    String feed_url = "https://rollerweblogger.org/roller/feed/entries/atom";
    
    @BeforeEach
    public void setUp() throws Exception {
        // setup planet
        TestUtils.setupWeblogger();
    }
    
    @AfterEach
    public void tearDown() throws Exception {
    }

    @Test
    public void testFetchFeed() throws FetcherException {

        try {
            FeedFetcher feedFetcher = WebloggerFactory.getWeblogger().getFeedFetcher();
            
            // fetch feed
            Subscription sub = feedFetcher.fetchSubscription(feed_url);
            assertNotNull(sub);
            assertEquals(feed_url, sub.getFeedURL());
            assertEquals("https://rollerweblogger.org/roller/", sub.getSiteURL());
            assertEquals("Blogging Roller", sub.getTitle());
            assertNotNull(sub.getLastUpdated());
            assertTrue(!sub.getEntries().isEmpty());

        } catch (FetcherException ex) {
            log.error("Error fetching feed", ex);
            throw ex;
        }
    }


    @Test
    public void testFetchFeedConditionally() throws FetcherException {

        try {
            FeedFetcher feedFetcher = WebloggerFactory.getWeblogger().getFeedFetcher();
            
            // fetch feed
            Subscription sub = feedFetcher.fetchSubscription(feed_url);
            assertNotNull(sub);
            assertEquals(feed_url, sub.getFeedURL());
            assertEquals("https://rollerweblogger.org/roller/", sub.getSiteURL());
            assertEquals("Blogging Roller", sub.getTitle());
            assertNotNull(sub.getLastUpdated());
            assertTrue(!sub.getEntries().isEmpty());
            
            // now do a conditional fetch and we should get back null
            Subscription updatedSub = feedFetcher.fetchSubscription(feed_url, sub.getLastUpdated());
            assertNull(updatedSub);

        } catch (FetcherException ex) {
            log.error("Error fetching feed", ex);
            throw ex;
        }
    }

    @Test
    public void testDestinationPolicyRejectsSpecialUseAddresses() throws Exception {
        String[] blockedIpv4 = {"0.0.0.0", "10.0.0.1", "100.64.0.1", "127.0.0.1",
                "169.254.1.1", "172.16.0.1", "192.0.0.1", "192.0.2.1", "192.88.99.1",
                "192.168.0.1", "198.18.0.1", "198.51.100.1", "203.0.113.1",
                "224.0.0.1", "240.0.0.1"};
        for (String address : blockedIpv4) {
            assertFalse(isPublicAddress(InetAddress.getByName(address)), address);
        }

        String[] blockedIpv6 = {"::", "::1", "fe80::1", "fc00::1", "ff02::1",
                "2001:db8::1", "2001:2::1", "2001:10::1", "2001:20::1", "2002::1", "3fff::1"};
        for (String address : blockedIpv6) {
            assertFalse(isPublicAddress(InetAddress.getByName(address)), address);
        }

        byte[] mappedLoopback = new byte[16];
        mappedLoopback[10] = (byte) 0xff;
        mappedLoopback[11] = (byte) 0xff;
        mappedLoopback[12] = 127;
        mappedLoopback[15] = 1;
        assertFalse(isPublicAddress(Inet6Address.getByAddress(null, mappedLoopback, -1)), "IPv4-mapped loopback");
    }

    @Test
    public void testMixedDnsAnswersAreRejected() throws Exception {
        InetAddress[] answers = {InetAddress.getByAddress(new byte[] {8, 8, 8, 8}),
                InetAddress.getByAddress(new byte[] {127, 0, 0, 1})};
        InvocationTargetException exception = assertThrows(InvocationTargetException.class,
                () -> validateAddresses(answers));
        assertTrue(exception.getCause() instanceof java.io.IOException);
    }

    @Test
    public void testPinnedResolverUsesOnlyValidatedDnsAnswers() throws Exception {
        AtomicInteger dnsLookups = new AtomicInteger();
        InetAddress[] vettedAnswers = {InetAddress.getByAddress(new byte[] {8, 8, 8, 8})};
        InetAddress[] reboundAnswers = {InetAddress.getByAddress(new byte[] {127, 0, 0, 1})};
        Function<String, InetAddress[]> simulatedDns = host ->
                dnsLookups.getAndIncrement() == 0 ? vettedAnswers : reboundAnswers;
        InetAddress[] validatedAnswers = simulatedDns.apply("feed.example");
        validateAddresses(validatedAnswers);
        DnsResolver resolver = pinnedResolver("feed.example", validatedAnswers);

        InetAddress[] firstResolution = resolver.resolve("feed.example");
        InetAddress[] reboundResolution = resolver.resolve("feed.example");
        assertArrayEquals(vettedAnswers, firstResolution);
        assertArrayEquals(vettedAnswers, reboundResolution);
        assertFalse(java.util.Arrays.equals(reboundAnswers, reboundResolution));
        assertEquals(1, dnsLookups.get());
        assertThrows(java.net.UnknownHostException.class, () -> resolver.resolve("other.example"));
    }

    private static boolean isPublicAddress(InetAddress address) throws Exception {
        Method method = RomeFeedFetcher.class.getDeclaredMethod("isPublicAddress", InetAddress.class);
        method.setAccessible(true);
        return (boolean) method.invoke(null, address);
    }

    private static void validateAddresses(InetAddress[] addresses) throws Exception {
        Method method = RomeFeedFetcher.class.getDeclaredMethod("validateAddresses", InetAddress[].class);
        method.setAccessible(true);
        method.invoke(null, (Object) addresses);
    }

    private static DnsResolver pinnedResolver(String host, InetAddress[] addresses) throws Exception {
        Method method = RomeFeedFetcher.class.getDeclaredMethod("pinnedResolver", String.class, InetAddress[].class);
        method.setAccessible(true);
        return (DnsResolver) method.invoke(null, host, addresses);
    }
}
