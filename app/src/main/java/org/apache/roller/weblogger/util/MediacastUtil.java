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

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.Socket;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.apache.roller.weblogger.config.WebloggerConfig;


/**
 * Utility for deailing with mediacast files.
 */
public final class MediacastUtil {
    
    private static final Log LOG = LogFactory.getLog(MediacastUtil.class);
    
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
        
        if(url == null || url.isBlank()) {
            return null;
        }
        
        MediacastResource resource = null;
        try {
            URI uri;
            try {
                uri = new URI(url);
            } catch (URISyntaxException e) {
                throw new MalformedURLException(e.getMessage());
            }
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null || uri.getRawUserInfo() != null
                    || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || !host.matches("(?i)[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*")
                    || host.matches("[0-9.]+") || host.endsWith(".")) {
                throw new MalformedURLException("Invalid URL authority or scheme");
            }

            String normalizedHost = host.toLowerCase(Locale.ROOT);
            String allowedHosts = WebloggerConfig.getProperty("mediacast.allowedHosts");
            if (allowedHosts == null || allowedHosts.isBlank()
                    || !Arrays.stream(allowedHosts.split(","))
                            .map(String::trim).map(value -> value.toLowerCase(Locale.ROOT))
                            .anyMatch(normalizedHost::equals)) {
                throw new IllegalArgumentException("Mediacast host is not authorized");
            }

            int port = uri.getPort() == -1 ? ("https".equalsIgnoreCase(scheme) ? 443 : 80) : uri.getPort();
            String allowedPorts = WebloggerConfig.getProperty("mediacast.allowedPorts");
            String permittedPort = scheme.toLowerCase(Locale.ROOT) + ":" + port;
            if (port < 1 || port > 65535 || allowedPorts == null || allowedPorts.isBlank()
                    || !Arrays.stream(allowedPorts.split(","))
                            .map(String::trim).anyMatch(permittedPort::equals)) {
                throw new IllegalArgumentException("Mediacast port is not permitted");
            }
            String expectedAuthority = uri.getPort() == -1 ? host : host + ":" + uri.getPort();
            if (!expectedAuthority.equalsIgnoreCase(uri.getRawAuthority())) {
                throw new MalformedURLException("Malformed URL authority");
            }

            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses.length == 0 || Arrays.stream(addresses).anyMatch(address -> !isPublicAddress(address))) {
                throw new IllegalArgumentException("Mediacast host resolves to a non-public address");
            }

            String target = uri.getRawPath();
            if (target == null || target.isEmpty()) {
                target = "/";
            }
            if (uri.getRawQuery() != null) {
                target += "?" + uri.getRawQuery();
            }

            int response = -1;
            String contentType = null;
            long length = -1;
            Exception lastFailure = null;
            for (InetAddress address : addresses) {
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress(address, port), 5000);
                    socket.setSoTimeout(5000);
                    Socket requestSocket = socket;
                    if ("https".equalsIgnoreCase(scheme)) {
                        SSLSocket sslSocket = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                                .createSocket(socket, host, port, true);
                        SSLParameters parameters = sslSocket.getSSLParameters();
                        parameters.setEndpointIdentificationAlgorithm("HTTPS");
                        parameters.setServerNames(java.util.Collections.singletonList(
                                new javax.net.ssl.SNIHostName(host)));
                        sslSocket.setSSLParameters(parameters);
                        sslSocket.startHandshake();
                        requestSocket = sslSocket;
                    }
                    BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                            requestSocket.getOutputStream(), StandardCharsets.ISO_8859_1));
                    writer.write("HEAD " + target + " HTTP/1.1\r\n");
                    writer.write("Host: " + host + ":" + port + "\r\nConnection: close\r\n\r\n");
                    writer.flush();

                    BufferedReader reader = new BufferedReader(new InputStreamReader(
                            requestSocket.getInputStream(), StandardCharsets.ISO_8859_1));
                    String statusLine = reader.readLine();
                    if (statusLine == null || !statusLine.matches("HTTP/\\d(?:\\.\\d)? \\d{3}.*")) {
                        throw new java.io.IOException("Invalid HTTP response");
                    }
                    int statusStart = statusLine.indexOf(' ') + 1;
                    response = Integer.parseInt(statusLine.substring(statusStart, statusStart + 3));
                    String header;
                    while ((header = reader.readLine()) != null && !header.isEmpty()) {
                        int separator = header.indexOf(':');
                        if (separator > 0) {
                            String name = header.substring(0, separator).trim();
                            String value = header.substring(separator + 1).trim();
                            if ("Content-Type".equalsIgnoreCase(name)) {
                                contentType = value;
                            } else if ("Content-Length".equalsIgnoreCase(name)) {
                                length = Long.parseLong(value);
                            }
                        }
                    }
                    lastFailure = null;
                    break;
                } catch (Exception e) {
                    lastFailure = e;
                }
            }
            if (lastFailure != null) {
                throw lastFailure;
            }

            if(response != 200) {
                LOG.debug("Mediacast error " + response + " from url " + url);
                throw new MediacastException(BAD_RESPONSE, "weblogEdit.mediaCastResponseError");
            } else {
                if(contentType == null || length < 0) {
                    LOG.debug("Response valid, but contentType or length is invalid");
                    throw new MediacastException(INCOMPLETE, "weblogEdit.mediaCastLacksContentTypeOrLength");
                }

                resource = new MediacastResource(url, contentType, length);
                LOG.debug("Valid mediacast resource = " + resource.toString());

            }
        } catch (MalformedURLException mfue) {
            LOG.debug("Malformed MediaCast url: " + url);
            throw new MediacastException(BAD_URL, "weblogEdit.mediaCastUrlMalformed", mfue);
        } catch (Exception e) {
            LOG.error("ERROR while checking MediaCast URL: " + url + ": " + e.getMessage());
            throw new MediacastException(CHECK_FAILED, "weblogEdit.mediaCastFailedFetchingInfo", e);
        }
        return resource;
    }

    private static boolean isPublicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            int first = bytes[0] & 0xff;
            int second = bytes[1] & 0xff;
            int third = bytes[2] & 0xff;
            return first != 0 && first < 224
                    && !(first == 10)
                    && !(first == 100 && second >= 64 && second <= 127)
                    && !(first == 127)
                    && !(first == 169 && second == 254)
                    && !(first == 172 && second >= 16 && second <= 31)
                    && !(first == 192 && second == 0)
                    && !(first == 192 && second == 2)
                    && !(first == 192 && second == 88 && third == 99)
                    && !(first == 192 && second == 168)
                    && !(first == 198 && (second == 18 || second == 19))
                    && !(first == 198 && second == 51 && third == 100)
                    && !(first == 203 && second == 0 && third == 113);
        }
        return (bytes[0] & 0xe0) == 0x20
                && !(bytes[0] == 0x20 && bytes[1] == 0x01 && (bytes[2] & 0xff) < 2)
                && !(bytes[0] == 0x20 && bytes[1] == 0x01
                        && (bytes[2] & 0xff) == 0x0d && (bytes[3] & 0xff) == 0xb8)
                && !(bytes[0] == 0x20 && bytes[1] == 0x02)
                && !(bytes[0] == 0x3f && (bytes[1] & 0xf0) == 0xf0);
    }

}
