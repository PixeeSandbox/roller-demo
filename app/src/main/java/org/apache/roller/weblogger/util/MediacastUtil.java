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

package org.apache.roller.weblogger.util;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Locale;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpHead;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;


/**
 * Utility for deailing with mediacast files.
 */
public final class MediacastUtil {
    
    private static final Log LOG = LogFactory.getLog(MediacastUtil.class);
    private static final String ALLOWED_HOSTS_PROPERTY = "roller.mediacast.allowedHosts";

    @FunctionalInterface
    interface RequestExecutor {
        String[] execute(URI uri, InetAddress[] addresses, DnsResolver resolver) throws Exception;
    }

    private static final class ValidatingDnsResolver implements DnsResolver {
        private final String host;
        private final DnsResolver delegate;
        private InetAddress[] addresses;

        private ValidatingDnsResolver(String host, DnsResolver delegate) {
            this.host = host;
            this.delegate = delegate;
        }

        @Override
        public synchronized InetAddress[] resolve(String requestedHost) throws UnknownHostException {
            if (!host.equals(normalizeHost(requestedHost))) {
                throw new UnknownHostException("Unvalidated hostname");
            }
            if (addresses == null) {
                InetAddress[] resolved = delegate.resolve(host);
                if (resolved == null || resolved.length == 0) {
                    throw new UnknownHostException("No addresses found");
                }
                for (InetAddress address : resolved) {
                    if (!isPublicAddress(address)) {
                        throw new UnknownHostException("Host resolves to a non-public address");
                    }
                }
                addresses = resolved.clone();
            }
            return addresses.clone();
        }

        @Override
        public String resolveCanonicalHostname(String requestedHost) throws UnknownHostException {
            if (!host.equals(normalizeHost(requestedHost))) {
                throw new UnknownHostException("Unvalidated hostname");
            }
            return host;
        }
    }
    
    public static final int BAD_URL = 1;
    public static final int CHECK_FAILED = 2;
    public static final int BAD_RESPONSE = 3;
    public static final int INCOMPLETE = 4;
    
    
    // non-instantiable
    private MediacastUtil() {}
    
    
    /**
     * Validate a Mediacast resource.
     */
    public static MediacastResource lookupResource(String url)
            throws MediacastException {
        DnsResolver systemResolver = new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                return InetAddress.getAllByName(host);
            }

            @Override
            public String resolveCanonicalHostname(String host) {
                return host;
            }
        };
        return lookupResource(url, systemResolver, MediacastUtil::executeHeadRequest);
    }

    static MediacastResource lookupResource(String url, DnsResolver dnsResolver, RequestExecutor executor)
            throws MediacastException {
        if(url == null || url.isBlank()) {
            return null;
        }

        try {
            URI uri = new URI(url);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null || uri.getRawUserInfo() != null
                    || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
                throw new URISyntaxException(url, "Unsupported or malformed URL");
            }
            int port = uri.getPort();
            if (uri.getRawAuthority().endsWith(":")
                    || (port != -1 && port != (scheme.equalsIgnoreCase("https") ? 443 : 80))) {
                throw new URISyntaxException(url, "Unsupported URL port");
            }
            host = host.toLowerCase(Locale.ROOT);
            if (host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length() - 1);
            }

            // TODO(developer): Replace the empty roller.mediacast.allowedHosts allowlist with approved deployment hostnames.
            String configuredHosts = System.getProperty(ALLOWED_HOSTS_PROPERTY, "");
            boolean approved = Arrays.stream(configuredHosts.split(","))
                    .map(String::trim).map(value -> value.toLowerCase(Locale.ROOT))
                    .anyMatch(host::equals);
            if (!approved) {
                throw new URISyntaxException(url, "Host is not approved");
            }

            DnsResolver validatedResolver = new ValidatingDnsResolver(host, dnsResolver);
            InetAddress[] addresses = validatedResolver.resolve(host);
            String[] response = executor.execute(uri, addresses.clone(), validatedResolver);
            int status = Integer.parseInt(response[0]);
            String message = response[1];
            if(status != 200) {
                LOG.debug("Mediacast error " + status + ":" + message + " from url " + url);
                throw new MediacastException(BAD_RESPONSE, "weblogEdit.mediaCastResponseError");
            }

            String contentType = response[2];
            long length;
            try {
                length = Long.parseLong(response[3]);
            } catch (NumberFormatException e) {
                length = -1;
            }
            if(contentType == null || length == -1) {
                LOG.debug("Response valid, but contentType or length is invalid");
                throw new MediacastException(INCOMPLETE, "weblogEdit.mediaCastLacksContentTypeOrLength");
            }

            MediacastResource resource = new MediacastResource(url, contentType, length);
            LOG.debug("Valid mediacast resource = " + resource.toString());
            return resource;
        } catch (URISyntaxException e) {
            LOG.debug("Malformed MediaCast url: " + url);
            throw new MediacastException(BAD_URL, "weblogEdit.mediaCastUrlMalformed", e);
        } catch (MediacastException e) {
            throw e;
        } catch (Exception e) {
            LOG.error("ERROR while checking MediaCast URL: " + url + ": " + e.getMessage());
            throw new MediacastException(CHECK_FAILED, "weblogEdit.mediaCastFailedFetchingInfo", e);
        }
    }

    private static String[] executeHeadRequest(URI uri, InetAddress[] addresses, DnsResolver resolver) throws Exception {
        try (CloseableHttpClient client = HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setDnsResolver(resolver).build())
                .disableRedirectHandling().build();
             CloseableHttpResponse response = client.execute(new HttpHead(uri))) {
            String contentType = response.getFirstHeader("Content-Type") == null ? null
                    : response.getFirstHeader("Content-Type").getValue();
            String contentLength = response.getFirstHeader("Content-Length") == null ? "-1"
                    : response.getFirstHeader("Content-Length").getValue();
            return new String[] { Integer.toString(response.getCode()), response.getReasonPhrase(),
                    contentType, contentLength };
        }
    }

    private static String normalizeHost(String host) {
        String normalized = host.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            return normalized.substring(1, normalized.length() - 1);
        }
        return normalized;
    }

    private static boolean isPublicAddress(InetAddress address) {
        if (address == null || address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address) {
            return isPublicIpv4(bytes);
        }
        if (!(address instanceof Inet6Address) || bytes.length != 16) {
            return false;
        }
        if (isIpv4Mapped(bytes)) {
            return isPublicIpv4(Arrays.copyOfRange(bytes, 12, 16));
        }
        int first = bytes[0] & 0xff;
        int second = bytes[1] & 0xff;
        boolean globallyRoutable = (first & 0xe0) == 0x20;
        boolean special2001 = first == 0x20 && second == 0x01 && (bytes[2] & 0xff) <= 0x01;
        boolean documentation = first == 0x20 && second == 0x01
                && (bytes[2] & 0xff) == 0x0d && (bytes[3] & 0xff) == 0xb8;
        boolean sixToFour = first == 0x20 && second == 0x02;
        boolean documentation3fff = first == 0x3f && (second & 0xf0) == 0xf0;
        return globallyRoutable && !special2001 && !documentation && !sixToFour && !documentation3fff;
    }

    private static boolean isIpv4Mapped(byte[] bytes) {
        for (int i = 0; i < 10; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return (bytes[10] & 0xff) == 0xff && (bytes[11] & 0xff) == 0xff;
    }

    private static boolean isPublicIpv4(byte[] bytes) {
        int a = bytes[0] & 0xff;
        int b = bytes[1] & 0xff;
        int c = bytes[2] & 0xff;
        return !(a == 0 || a == 10 || a == 127 || a >= 224
                || (a == 100 && b >= 64 && b <= 127)
                || (a == 169 && b == 254)
                || (a == 172 && b >= 16 && b <= 31)
                || (a == 192 && (b == 168 || (b == 0 && (c == 0 || c == 2))
                    || (b == 88 && c == 99)))
                || (a == 198 && ((b == 18 || b == 19) || (b == 51 && c == 100)))
                || (a == 203 && b == 0 && c == 113)
                || a >= 240);
    }
    
}
