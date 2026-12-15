/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  The ASF licenses this file to You
 * under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.  For additional information regarding
 * copyright in this work, please see the NOTICE file in the top level
 * directory of this distribution.
 */

package org.apache.roller.planet.business.fetcher;

import com.rometools.rome.feed.module.DCModule;
import com.rometools.rome.feed.synd.SyndCategory;
import com.rometools.rome.feed.synd.SyndContent;
import com.rometools.rome.feed.synd.SyndEntry;
import com.rometools.rome.feed.synd.SyndFeed;
import com.rometools.rome.io.FeedException;
import com.rometools.rome.io.SyndFeedInput;
import com.rometools.rome.io.XmlReader;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.sql.Timestamp;
import java.util.Locale;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import org.apache.commons.text.StringEscapeUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.apache.roller.planet.pojos.SubscriptionEntry;
import org.apache.roller.planet.pojos.Subscription;



/**
 * A FeedFetcher based on Apache ROME and Apache HttpClient.
 */
public class RomeFeedFetcher implements FeedFetcher {
    
    private static final Log log = LogFactory.getLog(RomeFeedFetcher.class);
    
    private static final int REQUEST_TIMEOUT_SECONDS = 3;
    
    /**
     * @inheritDoc
     */
    @Override
    public Subscription fetchSubscription(String feedURL) throws FetcherException {
        return fetchSubscription(feedURL, null);
    }
    
    
    /**
     * @inheritDoc
     */
    @Override
    public Subscription fetchSubscription(String feedURL, Date lastModified) throws FetcherException {

        if(feedURL == null) {
            throw new IllegalArgumentException("feed url cannot be null");
        }
        
        // fetch the feed
        log.debug("Fetching feed: "+feedURL);
        SyndFeed feed;
        try {
            feed = fetchFeed(feedURL);
        } catch (FeedException | IOException ex) {
            throw new FetcherException("Error fetching subscription - "+feedURL, ex);
        }
        
        log.debug("Feed pulled, extracting data into Subscription");
        
        // build planet subscription from fetched feed
        Subscription newSub = new Subscription();
        newSub.setFeedURL(feedURL);
        newSub.setSiteURL(feed.getLink());
        newSub.setTitle(feed.getTitle());
        newSub.setAuthor(feed.getAuthor());
        newSub.setLastUpdated(feed.getPublishedDate());
        
        
        // normalize any data that couldn't be properly extracted
        if(newSub.getSiteURL() == null) {
            // set the site url to the feed url then
            newSub.setSiteURL(newSub.getFeedURL());
        }
        if(newSub.getAuthor() == null) {
            // set the author to the title
            newSub.setAuthor(newSub.getTitle());
        }
        
        // check if feed is unchanged and bail now if so
        if(lastModified != null && newSub.getLastUpdated() != null &&
                !newSub.getLastUpdated().after(lastModified)) {
            return null;
        }
        
        if(log.isDebugEnabled()) {
            log.debug("Subscription is: " + newSub.toString());
        }
        
        
        // some kludge to deal with feeds w/ no entry dates
        // we assign arbitrary dates chronologically by entry starting either
        // from the current time or the last update time of the subscription
        Calendar cal = Calendar.getInstance();
        if (newSub.getLastUpdated() != null) {
            cal.setTime(newSub.getLastUpdated());
        } else {
            cal.setTime(new Date());
            cal.add(Calendar.DATE, -1);
        }
        
        // add entries
        List<SyndEntry> feedEntries = feed.getEntries();
        for (SyndEntry feedEntry : feedEntries) {
            SubscriptionEntry newEntry = buildEntry(feedEntry);
            
            // some kludge to handle feeds with no entry dates
            if (newEntry.getPubTime() == null) {
                log.debug("No published date, assigning fake date for "+feedURL);
                newEntry.setPubTime(new Timestamp(cal.getTimeInMillis()));
                cal.add(Calendar.DATE, -1);
            }
            
            newSub.addEntry(newEntry);
        }
        
        log.debug(feedEntries.size()+" entries included");
        
        return newSub;
    }
    
    
    // build a SubscriptionEntry from Rome SyndEntry and SyndFeed
    private SubscriptionEntry buildEntry(SyndEntry romeEntry) {
        
        // if we don't have a permalink then we can't continue
        if(romeEntry.getLink() == null) {
            return null;
        }
        
        SubscriptionEntry newEntry = new SubscriptionEntry();
        
        newEntry.setTitle(romeEntry.getTitle());
        newEntry.setPermalink(romeEntry.getLink());
        
        // Play some games to get the author
        DCModule entrydc = (DCModule)romeEntry.getModule(DCModule.URI);
        if (romeEntry.getAuthor() != null) {
            newEntry.setAuthor(romeEntry.getAuthor());
        } else {
            // use <dc:creator>
            newEntry.setAuthor(entrydc.getCreator());
        }
        
        // Play some games to get the updated date
        if (romeEntry.getUpdatedDate() != null) {
            newEntry.setUpdateTime(new Timestamp(romeEntry.getUpdatedDate().getTime()));
        }
        // TODO: should we set a default update time here?
        
        // And more games getting publish date
        if (romeEntry.getPublishedDate() != null) {
            // use <pubDate>
            newEntry.setPubTime(new Timestamp(romeEntry.getPublishedDate().getTime()));
        } else if (entrydc != null && entrydc.getDate() != null) {
            // use <dc:date>
            newEntry.setPubTime(new Timestamp(entrydc.getDate().getTime()));
        } else {
            newEntry.setPubTime(newEntry.getUpdateTime());
        }
        
        // get content and unescape if it is 'text/plain'
        if (!romeEntry.getContents().isEmpty()) {
            SyndContent content= romeEntry.getContents().get(0);
            if (content != null && content.getType().equals("text/plain")) {
                newEntry.setText(StringEscapeUtils.unescapeHtml4(content.getValue()));
            } else if (content != null) {
                newEntry.setText(content.getValue());
            }
        }
        
        // no content, try summary
        if (StringUtils.isBlank(newEntry.getText()) && romeEntry.getDescription() != null)  {
            newEntry.setText(romeEntry.getDescription().getValue());
        }
        
        // copy categories
        if (!romeEntry.getCategories().isEmpty()) {
            List<String> list = new ArrayList<>();
            for (SyndCategory cat : romeEntry.getCategories()) {
                list.add(cat.getName());
            }
            newEntry.setCategoriesString(list);
        }
        
        return newEntry;
    }
    
    private SyndFeed fetchFeed(String url) throws IOException, FeedException {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException ex) {
            throw new IOException("Invalid feed URL", ex);
        }

        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
                || host == null || host.isEmpty() || uri.getRawUserInfo() != null
                || (uri.getPort() != -1 && uri.getPort() != 80 && uri.getPort() != 443)) {
            throw new IOException("Feed URL must have a valid HTTP(S) host and permitted port");
        }
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }

        InetAddress[] addresses = InetAddress.getAllByName(host);
        validateAddresses(addresses);

        DnsResolver resolver = pinnedResolver(host, addresses);
        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectTimeout(Timeout.ofSeconds(REQUEST_TIMEOUT_SECONDS))
                .setResponseTimeout(Timeout.ofSeconds(REQUEST_TIMEOUT_SECONDS))
                .build();
        PoolingHttpClientConnectionManager connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(resolver)
                .build();
        try (CloseableHttpClient client = HttpClients.custom()
                .setConnectionManager(connectionManager)
                .setDefaultRequestConfig(requestConfig)
                .disableRedirectHandling()
                .build()) {
            HttpGet request = new HttpGet(uri);
            request.setHeader("User-Agent", "RollerPlanetAggregator");
            try (CloseableHttpResponse response = client.execute(request)) {
                if (response.getEntity() == null) {
                    throw new IOException("Feed response has no content");
                }
                try (XmlReader reader = new XmlReader(response.getEntity().getContent())) {
                    return new SyndFeedInput().build(reader);
                }
            }
        }
    }

    private static void validateAddresses(InetAddress[] addresses) throws IOException {
        if (addresses.length == 0) {
            throw new IOException("Feed host resolved to no addresses");
        }
        for (InetAddress address : addresses) {
            if (!isPublicAddress(address)) {
                throw new IOException("Feed host resolved to a prohibited address");
            }
        }
    }

    private static DnsResolver pinnedResolver(String host, InetAddress[] addresses) {
        InetAddress[] pinnedAddresses = addresses.clone();
        String pinnedHost = host.toLowerCase(Locale.ROOT);
        return new DnsResolver() {
            @Override
            public InetAddress[] resolve(String requestedHost) throws UnknownHostException {
                if (!pinnedHost.equals(requestedHost.toLowerCase(Locale.ROOT))) {
                    throw new UnknownHostException(requestedHost);
                }
                return pinnedAddresses.clone();
            }

            @Override
            public String resolveCanonicalHostname(String requestedHost) throws UnknownHostException {
                if (!pinnedHost.equals(requestedHost.toLowerCase(Locale.ROOT))) {
                    throw new UnknownHostException(requestedHost);
                }
                return pinnedHost;
            }
        };
    }

    private static boolean isPublicAddress(InetAddress address) {
        byte[] bytes = address.getAddress();
        if (bytes.length == 4 || address instanceof Inet4Address) {
            return isPublicIpv4(bytes);
        }
        if (!(address instanceof Inet6Address) || bytes.length != 16) {
            return false;
        }

        boolean mappedIpv4 = true;
        for (int i = 0; i < 10; i++) {
            mappedIpv4 &= bytes[i] == 0;
        }
        mappedIpv4 &= (bytes[10] & 0xff) == 0xff && (bytes[11] & 0xff) == 0xff;
        if (mappedIpv4) {
            try {
                return isPublicIpv4(InetAddress.getByAddress(new byte[] {
                        bytes[12], bytes[13], bytes[14], bytes[15]}).getAddress());
            } catch (UnknownHostException ex) {
                return false;
            }
        }

        // Only global-unicast IPv6 is eligible; exclude special-purpose assignments.
        return (bytes[0] & 0xe0) == 0x20
                && !matchesIpv6(bytes, new byte[] {0x20, 0x01, 0x00, 0x00}, 23)
                && !matchesIpv6(bytes, new byte[] {0x20, 0x01, 0x00, 0x02, 0x00, 0x00}, 48)
                && !matchesIpv6(bytes, new byte[] {0x20, 0x01, 0x00, 0x10}, 28)
                && !matchesIpv6(bytes, new byte[] {0x20, 0x01, 0x00, 0x20}, 28)
                && !matchesIpv6(bytes, new byte[] {0x20, 0x01, 0x0d, (byte) 0xb8}, 32)
                && !matchesIpv6(bytes, new byte[] {0x20, 0x02}, 16)
                && !matchesIpv6(bytes, new byte[] {0x3f, (byte) 0xff}, 20);
    }

    private static boolean isPublicIpv4(byte[] address) {
        if (address.length != 4) {
            return false;
        }
        return !(matchesIpv4(address, 0, 8)
                || matchesIpv4(address, 0x0a000000, 8)
                || matchesIpv4(address, 0x64400000, 10)
                || matchesIpv4(address, 0x7f000000, 8)
                || matchesIpv4(address, 0xa9fe0000, 16)
                || matchesIpv4(address, 0xac100000, 12)
                || matchesIpv4(address, 0xc0000000, 24)
                || matchesIpv4(address, 0xc0000200, 24)
                || matchesIpv4(address, 0xc0586300, 24)
                || matchesIpv4(address, 0xc0a80000, 16)
                || matchesIpv4(address, 0xc6120000, 15)
                || matchesIpv4(address, 0xc6336400, 24)
                || matchesIpv4(address, 0xcb007100, 24)
                || matchesIpv4(address, 0xe0000000, 4)
                || matchesIpv4(address, 0xf0000000, 4));
    }

    private static boolean matchesIpv4(byte[] address, int network, int prefixLength) {
        int value = (address[0] & 0xff) << 24 | (address[1] & 0xff) << 16
                | (address[2] & 0xff) << 8 | address[3] & 0xff;
        int mask = prefixLength == 0 ? 0 : -1 << (32 - prefixLength);
        return (value & mask) == (network & mask);
    }

    private static boolean matchesIpv6(byte[] address, byte[] network, int prefixLength) {
        int wholeBytes = prefixLength / 8;
        for (int i = 0; i < wholeBytes; i++) {
            if (address[i] != network[i]) {
                return false;
            }
        }
        int remainingBits = prefixLength % 8;
        if (remainingBits == 0) {
            return true;
        }
        int mask = 0xff << (8 - remainingBits);
        return (address[wholeBytes] & mask) == (network[wholeBytes] & mask);
    }
    
}
