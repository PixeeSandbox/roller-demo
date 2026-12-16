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
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.net.ssl.SNIHostName;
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
        
        try {
            URI uri = new URI(url);
            String scheme = uri.getScheme();
            if(scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
                    || uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
                throw new IllegalArgumentException("Unsupported or malformed MediaCast URL");
            }

            String host = uri.getHost();
            if(!isValidHost(host)) {
                throw new IllegalArgumentException("Malformed MediaCast host");
            }
            host = host.toLowerCase(Locale.ROOT);
            String rawAuthority = uri.getRawAuthority();
            int parsedPort = uri.getPort();
            String expectedAuthority = host + (parsedPort == -1 ? "" : ":" + parsedPort);
            if(rawAuthority == null || !rawAuthority.equalsIgnoreCase(expectedAuthority)) {
                throw new IllegalArgumentException("Ambiguous MediaCast authority");
            }

            String configuredHosts = WebloggerConfig.getProperty("mediacast.allowedHosts");
            if(configuredHosts == null || configuredHosts.isBlank()
                    || !isHostAllowed(configuredHosts, host)) {
                throw new IllegalArgumentException("MediaCast host is not authorized");
            }

            int port = uri.getPort();
            if(port == -1) {
                port = scheme.equalsIgnoreCase("https") ? 443 : 80;
            }
            if(port < 1 || port > 65535 || !isPortAllowed(port)) {
                throw new IllegalArgumentException("MediaCast port is not authorized");
            }

            InetAddress[] resolved = InetAddress.getAllByName(host);
            if(resolved.length == 0) {
                throw new UnknownHostException(host);
            }
            List<InetAddress> addresses = new ArrayList<>();
            for(InetAddress address : resolved) {
                if(!isPublicAddress(address)) {
                    throw new IllegalArgumentException("MediaCast host resolves to a non-public address");
                }
                addresses.add(address);
            }

            String path = uri.getRawPath();
            if(path == null || path.isEmpty()) {
                path = "/";
            }
            if(uri.getRawQuery() != null) {
                path += "?" + uri.getRawQuery();
            }
            String hostHeader = host + (port == (scheme.equalsIgnoreCase("https") ? 443 : 80)
                    ? "" : ":" + port);

            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(addresses.get(0), port), 10000);
                socket.setSoTimeout(10000);
                Socket requestSocket = socket;
                if(scheme.equalsIgnoreCase("https")) {
                    SSLSocket sslSocket = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                            .createSocket(socket, host, port, true);
                    SSLParameters sslParameters = sslSocket.getSSLParameters();
                    sslParameters.setEndpointIdentificationAlgorithm("HTTPS");
                    sslParameters.setServerNames(List.of(new SNIHostName(host)));
                    sslSocket.setSSLParameters(sslParameters);
                    sslSocket.startHandshake();
                    requestSocket = sslSocket;
                }

                OutputStream output = requestSocket.getOutputStream();
                String request = "HEAD " + path + " HTTP/1.1\r\nHost: " + hostHeader
                        + "\r\nConnection: close\r\n\r\n";
                output.write(request.getBytes(StandardCharsets.US_ASCII));
                output.flush();

                BufferedReader reader = new BufferedReader(new InputStreamReader(
                        requestSocket.getInputStream(), StandardCharsets.ISO_8859_1));
                String statusLine = reader.readLine();
                if(statusLine == null || !statusLine.matches("HTTP/1\\.[01] [0-9]{3}.*")) {
                    throw new IllegalArgumentException("Invalid HTTP response");
                }
                int response = Integer.parseInt(statusLine.substring(9, 12));
                String contentType = null;
                long length = -1;
                String header;
                while((header = reader.readLine()) != null && !header.isEmpty()) {
                    int separator = header.indexOf(':');
                    if(separator <= 0) {
                        continue;
                    }
                    String name = header.substring(0, separator).trim();
                    String value = header.substring(separator + 1).trim();
                    if(name.equalsIgnoreCase("Content-Type")) {
                        contentType = value;
                    } else if(name.equalsIgnoreCase("Content-Length")) {
                        length = Long.parseLong(value);
                    }
                }

                if(response != 200) {
                    LOG.debug("Mediacast error " + response + " from url " + url);
                    throw new MediacastException(BAD_RESPONSE, "weblogEdit.mediaCastResponseError");
                }
                if(contentType == null || length == -1) {
                    LOG.debug("Response valid, but contentType or length is invalid");
                    throw new MediacastException(INCOMPLETE, "weblogEdit.mediaCastLacksContentTypeOrLength");
                }
                MediacastResource resource = new MediacastResource(url, contentType, length);
                LOG.debug("Valid mediacast resource = " + resource.toString());
                return resource;
            }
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

    private static boolean isValidHost(String host) {
        if(host == null || host.length() > 253 || host.endsWith(".")) {
            return false;
        }
        String[] labels = host.split("\\.", -1);
        boolean numericAddress = true;
        for(String label : labels) {
            numericAddress &= label.matches("(?:[0-9]+|0[xX][0-9a-fA-F]+)");
        }
        if(numericAddress || labels.length < 2) {
            return false;
        }
        for(String label : labels) {
            if(label.isEmpty() || label.length() > 63 || !label.matches("[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?")) {
                return false;
            }
        }
        return true;
    }

    private static boolean isHostAllowed(String configuredHosts, String host) {
        for(String allowedHost : configuredHosts.split(",")) {
            if(host.equals(allowedHost.trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPortAllowed(int port) {
        String configuredPorts = WebloggerConfig.getProperty("mediacast.allowedPorts");
        if(configuredPorts == null || configuredPorts.isBlank()) {
            return false;
        }
        for(String allowedPort : configuredPorts.split(",")) {
            try {
                if(port == Integer.parseInt(allowedPort.trim())) {
                    return true;
                }
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
        return false;
    }

    private static boolean isPublicAddress(InetAddress address) {
        if(address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        if(bytes.length == 4) {
            int first = bytes[0] & 0xff;
            int second = bytes[1] & 0xff;
            int third = bytes[2] & 0xff;
            return first != 0 && first < 224
                    && !(first == 100 && second >= 64 && second <= 127)
                    && !(first == 192 && second == 0)
                    && !(first == 192 && second == 88 && third == 99)
                    && !(first == 198 && (second == 18 || second == 19))
                    && !(first == 198 && second == 51 && third == 100)
                    && !(first == 203 && second == 0 && third == 113);
        }
        return bytes.length == 16 && (bytes[0] & 0xe0) == 0x20
                && !(bytes[0] == 0x20 && bytes[1] == 0x01
                    && (bytes[2] & 0xfe) == 0)
                && !(bytes[0] == 0x20 && bytes[1] == 0x02)
                && !(bytes[0] == 0x3f && (bytes[1] & 0xf0) == 0xf0);
    }
    
}
